#pragma once
#include <d3d11_1.h>
#include <algorithm>
#include <memory>
#include <winrt/base.h>

namespace flowlight {
using winrt::com_ptr;
using winrt::check_hresult;

// NV12 chroma shares a sample across each 2x2 block. Keep the picture and margins even.
inline RECT fit(UINT sourceW, UINT sourceH, UINT width, UINT height) {
    const double scale = std::min({double(width)/sourceW, double(height)/sourceH, 1.0});
    const LONG w = std::max(2L, LONG(sourceW*scale + 1e-7) & ~1L);
    const LONG h = std::max(2L, LONG(sourceH*scale + 1e-7) & ~1L);
    const LONG left = ((LONG(width)-w)/2) & ~1L, top = ((LONG(height)-h)/2) & ~1L;
    return {left, top, left+w, top+h};
}

struct Mapped {
    ID3D11DeviceContext* context;
    ID3D11Texture2D* texture;
    D3D11_MAPPED_SUBRESOURCE data{};
    Mapped(ID3D11DeviceContext* ctx, ID3D11Texture2D* surface) : context(ctx), texture(surface) {
        check_hresult(context->Map(texture, 0, D3D11_MAP_READ, 0, &data));
    }
    ~Mapped() { context->Unmap(texture, 0); }
    Mapped(const Mapped&) = delete;
};

inline com_ptr<ID3D11Texture2D> surface(ID3D11Device* device, UINT w, UINT h, DXGI_FORMAT format, bool staging) {
    D3D11_TEXTURE2D_DESC d{};
    d.Width = w;
    d.Height = h;
    d.MipLevels = d.ArraySize = d.SampleDesc.Count = 1;
    d.Format = format;
    d.Usage = staging ? D3D11_USAGE_STAGING : D3D11_USAGE_DEFAULT;
    d.BindFlags = staging ? 0 : D3D11_BIND_RENDER_TARGET;
    d.CPUAccessFlags = staging ? D3D11_CPU_ACCESS_READ : 0;
    com_ptr<ID3D11Texture2D> result;
    check_hresult(device->CreateTexture2D(&d, nullptr, result.put()));
    return result;
}

// A WGC frame can be a borrowed, shader-only texture. Keep one compatible input
// on the same device instead of retaining WGC surfaces or allocating views per frame.
class VideoProcessor {
    com_ptr<ID3D11VideoContext> video;
    com_ptr<ID3D11VideoProcessor> processor;
    com_ptr<ID3D11Texture2D> input, output, readback;
    com_ptr<ID3D11VideoProcessorInputView> inputView;
    com_ptr<ID3D11VideoProcessorOutputView> outputView;
    const UINT width, height;
    UINT sequence{};

public:
    VideoProcessor(ID3D11Device* device, ID3D11DeviceContext* context, UINT sw, UINT sh,
                   UINT w, UINT h, UINT fps, const RECT& dest) : width(w), height(h) {
        com_ptr<ID3D11VideoDevice> factory;
        check_hresult(device->QueryInterface(IID_PPV_ARGS(factory.put())));
        check_hresult(context->QueryInterface(IID_PPV_ARGS(video.put())));
        D3D11_VIDEO_PROCESSOR_CONTENT_DESC content{};
        content.InputFrameFormat = D3D11_VIDEO_FRAME_FORMAT_PROGRESSIVE;
        content.InputWidth = sw;
        content.InputHeight = sh;
        content.OutputWidth = w;
        content.OutputHeight = h;
        content.InputFrameRate = content.OutputFrameRate = {fps, 1};
        content.Usage = D3D11_VIDEO_USAGE_OPTIMAL_SPEED;
        com_ptr<ID3D11VideoProcessorEnumerator> modes;
        check_hresult(factory->CreateVideoProcessorEnumerator(&content, modes.put()));
        UINT from{}, to{};
        check_hresult(modes->CheckVideoProcessorFormat(DXGI_FORMAT_B8G8R8A8_UNORM, &from));
        check_hresult(modes->CheckVideoProcessorFormat(DXGI_FORMAT_NV12, &to));
        if (!(from & D3D11_VIDEO_PROCESSOR_FORMAT_SUPPORT_INPUT) ||
            !(to & D3D11_VIDEO_PROCESSOR_FORMAT_SUPPORT_OUTPUT)) throw winrt::hresult_not_implemented();
        check_hresult(factory->CreateVideoProcessor(modes.get(), 0, processor.put()));

        input = surface(device, sw, sh, DXGI_FORMAT_B8G8R8A8_UNORM, false);
        output = surface(device, w, h, DXGI_FORMAT_NV12, false);
        readback = surface(device, w, h, DXGI_FORMAT_NV12, true);
        D3D11_VIDEO_PROCESSOR_INPUT_VIEW_DESC in{};
        in.ViewDimension = D3D11_VPIV_DIMENSION_TEXTURE2D;
        check_hresult(factory->CreateVideoProcessorInputView(input.get(), modes.get(), &in, inputView.put()));
        D3D11_VIDEO_PROCESSOR_OUTPUT_VIEW_DESC out{};
        out.ViewDimension = D3D11_VPOV_DIMENSION_TEXTURE2D;
        check_hresult(factory->CreateVideoProcessorOutputView(output.get(), modes.get(), &out, outputView.put()));

        auto vp = processor.get();
        video->VideoProcessorSetStreamFrameFormat(vp, 0, D3D11_VIDEO_FRAME_FORMAT_PROGRESSIVE);
        video->VideoProcessorSetStreamAutoProcessingMode(vp, 0, FALSE);
        // Full-range BGRA to limited-range BT.601, matching the CPU fallback and preview.
        D3D11_VIDEO_PROCESSOR_COLOR_SPACE rgb{}, yuv{};
        rgb.Nominal_Range = D3D11_VIDEO_PROCESSOR_NOMINAL_RANGE_0_255;
        yuv.Nominal_Range = D3D11_VIDEO_PROCESSOR_NOMINAL_RANGE_16_235;
        yuv.YCbCr_Matrix = 0;
        video->VideoProcessorSetStreamColorSpace(vp, 0, &rgb);
        video->VideoProcessorSetOutputColorSpace(vp, &yuv);
        const RECT canvas{0, 0, LONG(w), LONG(h)};
        video->VideoProcessorSetOutputTargetRect(vp, TRUE, &canvas);
        video->VideoProcessorSetStreamDestRect(vp, 0, TRUE, &dest);
        D3D11_VIDEO_COLOR black{};
        black.YCbCr = {16.f/255, 128.f/255, 128.f/255, 1.f};
        video->VideoProcessorSetOutputBackgroundColor(vp, TRUE, &black);
    }

    void read(ID3D11DeviceContext* context, ID3D11Texture2D* source, BYTE* frame) {
        context->CopyResource(input.get(), source);
        D3D11_VIDEO_PROCESSOR_STREAM stream{};
        stream.Enable = TRUE;
        stream.pInputSurface = inputView.get();
        stream.InputFrameOrField = sequence;
        check_hresult(video->VideoProcessorBlt(processor.get(), outputView.get(), sequence++, 1, &stream));
        context->CopyResource(readback.get(), output.get());
        Mapped mapped(context, readback.get());
        auto pixels = static_cast<const BYTE*>(mapped.data.pData);
        const UINT stride = mapped.data.RowPitch;
        if (stride < width) throw winrt::hresult_error(E_UNEXPECTED);
        // NV12 has one pitch for both planes, including padding on narrow or portrait video.
        if (stride == width) memcpy(frame, pixels, size_t(width)*height*3/2);
        else for (UINT row=0; row<height+height/2; ++row)
            memcpy(frame+size_t(row)*width, pixels+size_t(row)*stride, width);
    }
};

// One converter per capture worker. Only the packed NV12 bytes cross into the encoder.
template<class Processor = VideoProcessor>
class FrameConverter {
    const UINT width, height, fps;
    UINT sourceW{}, sourceH{};
    RECT dest{};
    bool allowGpu;
    std::unique_ptr<Processor> processor;
    com_ptr<ID3D11Texture2D> cpu;

    // Compatibility path for drivers without BGRA -> NV12 video processing.
    void convert(const BYTE* bgra, UINT stride, BYTE* frame) const {
        const LONG w = dest.right-dest.left, h = dest.bottom-dest.top;
        auto uv = frame + width*height;
        memset(frame, 16, width*height);
        memset(uv, 128, width*height/2);
        for (int y = 0; y < h; y++) {
            auto row = bgra + size_t(y*sourceH/h)*stride;
            auto out = frame + (y+dest.top)*width + dest.left;
            auto color = uv + ((y+dest.top)/2)*width + dest.left;
            for (int x = 0; x < w; x++) {
                auto pixel = row + (x*sourceW/w)*4;
                int b = pixel[0], g = pixel[1], r = pixel[2];
                out[x] = BYTE(((66*r + 129*g + 25*b + 128) >> 8) + 16);
                if (!((x|y)&1)) {
                    color[x] = BYTE(((-38*r - 74*g + 112*b + 128) >> 8) + 128);
                    color[x+1] = BYTE(((112*r - 94*g - 18*b + 128) >> 8) + 128);
                }
            }
        }
    }

public:
    FrameConverter(UINT w, UINT h, UINT rate, bool preferGpu = true)
        : width(w), height(h), fps(rate), allowGpu(preferGpu) {}
    bool usingGpu() const { return processor != nullptr; }
    void read(ID3D11Device* device, ID3D11DeviceContext* context, ID3D11Texture2D* source,
              UINT w, UINT h, BYTE* frame) {
        if (sourceW != w || sourceH != h) {
            sourceW = w;
            sourceH = h;
            dest = fit(w, h, width, height);
            cpu = nullptr;
            processor.reset();
        }
        if (allowGpu) {
            try {
                if (!processor) processor = std::make_unique<Processor>(
                    device, context, w, h, width, height, fps, dest);
                processor->read(context, source, frame);
                return;
            } catch (const winrt::hresult_error&) {
                // Keep this exact frame and source. Do not retry rejected hardware on each poll.
                processor.reset();
                allowGpu = false;
                check_hresult(device->GetDeviceRemovedReason());
            }
        }
        if (!cpu) cpu = surface(device, w, h, DXGI_FORMAT_B8G8R8A8_UNORM, true);
        context->CopyResource(cpu.get(), source);
        Mapped mapped(context, cpu.get());
        convert(static_cast<const BYTE*>(mapped.data.pData), mapped.data.RowPitch, frame);
    }
};
} // namespace flowlight
