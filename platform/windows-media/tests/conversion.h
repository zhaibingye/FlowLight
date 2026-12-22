#pragma once
#include <chrono>
#include <cstdio>

// A texture is uploaded once. Every timed iteration performs conversion, readback and row packing.
struct ConversionProbe {
    com_ptr<ID3D11Device> device;
    com_ptr<ID3D11DeviceContext> context;

    ConversionProbe() {
        check_hresult(D3D11CreateDevice(nullptr, D3D_DRIVER_TYPE_HARDWARE, nullptr,
            D3D11_CREATE_DEVICE_BGRA_SUPPORT, nullptr, 0, D3D11_SDK_VERSION, device.put(), nullptr, context.put()));
    }

    com_ptr<ID3D11Texture2D> pattern(UINT w, UINT h) {
        auto image = flowlight::surface(device.get(), w, h, DXGI_FORMAT_B8G8R8A8_UNORM, false);
        std::vector<DWORD> bgra(w*h);
        const DWORD colors[] = {0xff000000, 0xffffffff, 0xffff0000, 0xff00ff00, 0xff0000ff};
        for (UINT y=0; y<h; ++y) for (UINT x=0; x<w; ++x)
            bgra[y*w+x] = colors[((x*5/w) + (y >= h/2 ? 1 : 0)) % 5];
        context->UpdateSubresource(image.get(), 0, nullptr, bgra.data(), w*4, 0);
        return image;
    }

    template<class Processor>
    bool check(flowlight::FrameConverter<Processor>& converter, UINT sw, UINT sh, UINT w, UINT h) {
        auto image = pattern(sw,sh);
        Bytes out(w*h*3/2, 0x66);
        converter.read(device.get(), context.get(), image.get(), sw, sh, out.data());
        auto rect = flowlight::fit(sw,sh,w,h);
        int errors = 0;
        auto sample = [&](UINT x, UINT y, int color) {
            static constexpr int yuv[][3] = {{16,128,128},{235,128,128},{82,90,240},{144,54,34},{41,240,110}};
            auto uv = w*h + (y/2)*w + (x&~1u);
            int values[] = {out[w*y+x], out[uv], out[uv+1]};
            for (int i=0;i<3;++i) if (abs(values[i]-yuv[color][i]) > 3) {
                if (++errors <= 3) printf("mismatch color=%d at %u,%u YUV=%d,%d,%d\n", color,x,y,values[0],values[1],values[2]);
                break;
            }
        };
        for (int i=0; i<5; ++i) {
            int x = rect.left + (2*i+1)*(rect.right-rect.left)/10;
            sample(x, rect.top+(rect.bottom-rect.top)/4, i);
            sample(x, rect.top+(rect.bottom-rect.top)*3/4, (i+1)%5);
        }
        if (rect.left > 1) { sample(0,h/2,0); sample(w-1,h/2,0); }
        if (rect.top > 1) { sample(w/2,0,0); sample(w/2,h-1,0); }
        printf("check %s %ux%u -> %ux%u errors=%d\n", converter.usingGpu() ? "GPU":"CPU", sw,sh,w,h,errors);
        return errors==0;
    }

    void run(UINT sw, UINT sh, UINT w, UINT h, bool gpu) {
        auto image = pattern(sw, sh);
        flowlight::FrameConverter converter(w, h, 60, gpu);
        Bytes out(w*h*3/2);
        auto read = [&] { converter.read(device.get(), context.get(), image.get(), sw, sh, out.data()); };
        for (int i=0; i<8; ++i) read();
        if (gpu && !converter.usingGpu()) { puts("GPU unavailable, CPU fallback"); return; }
        for (int round=0; round<3; ++round) {
            std::vector<double> times;
            using Clock = std::chrono::steady_clock;
            for (int i=0; i<60; ++i) {
                auto start = Clock::now();
                read();
                times.push_back(std::chrono::duration<double,std::milli>(Clock::now()-start).count());
            }
            std::sort(times.begin(), times.end());
            printf("%s %ux%u -> %ux%u round=%d median=%.3f p95=%.3f max=%.3f ms white=%u\n",
                gpu ? "GPU":"CPU", sw,sh,w,h, round+1, (times[29]+times[30])/2, times[56], times.back(), out[w*h/4+w*3/10]);
        }
    }
    struct Unsupported {
        inline static int attempts = 0;
        template<class... Args> Unsupported(Args&&...) { ++attempts; }
        void read(ID3D11DeviceContext*, ID3D11Texture2D*, BYTE*) {
            throw winrt::hresult_error(DXGI_ERROR_UNSUPPORTED);
        }
    };

    int test() {
        // Even a processor that opens and fails on the first blit must not lose that frame.
        flowlight::FrameConverter<Unsupported> rejected(854,480,60);
        if (!check(rejected,1920,1080,854,480) || !check(rejected,1920,1080,854,480) ||
            !check(rejected,360,640,854,480) || rejected.usingGpu() || Unsupported::attempts != 1) return 13;
        puts("unsupported processor: same-frame fallback, no retry after resize");
        for (bool gpu : {false,true}) {
            flowlight::FrameConverter converter(854,480,60,gpu);
            if (!check(converter,1920,1080,854,480) || !check(converter,360,640,854,480) ||
                !check(converter,321,177,854,480) || !check(converter,1920,600,854,480)) return 9;
            if (!gpu && converter.usingGpu()) return 10;
        }
        for (bool gpu : {false,true}) {
            run(1920,1080,1280,720,gpu);
            run(3840,2160,1920,1080,gpu);
            run(3840,2160,3840,2160,gpu);
        }
        return 0;
    }
};
