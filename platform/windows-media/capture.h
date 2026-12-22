#pragma once
#include <winrt/Windows.Graphics.Capture.h>
#include <winrt/Windows.Graphics.DirectX.Direct3D11.h>
#include <windows.graphics.capture.interop.h>
#include <windows.graphics.directx.direct3d11.interop.h>
#include "conversion.h"
#include <dwmapi.h>
#include <mmdeviceapi.h>
#include <audioclient.h>
#include <atomic>
#include <memory>
#include <algorithm>
#include <cmath>

namespace gc = winrt::Windows::Graphics::Capture;
namespace dx = winrt::Windows::Graphics::DirectX;
using dx::Direct3D11::IDirect3DDevice;
using winrt::Windows::Graphics::SizeInt32;

struct Pipeline {
    Apartment apartment;
    Encoder encoder;
    virtual ~Pipeline() = default;
    virtual int status() { return 0; }
    virtual void poll() = 0;
};

struct Video final : Pipeline {
    static bool sourcePresent(jlong handle, DWORD pid, DWORD tid) {
        if (pid) {
            DWORD actual{};
            return tid && GetWindowThreadProcessId(reinterpret_cast<HWND>(handle), &actual) == tid && actual == pid;
        }
        MONITORINFO info{sizeof(info)};
        return GetMonitorInfoW(reinterpret_cast<HMONITOR>(handle), &info) != FALSE;
    }
    int width, height, fps;
    HWND target{};
    HMONITOR display{};
    DWORD process{}, thread{};
    com_ptr<ID3D11Device> gpu;
    com_ptr<ID3D11DeviceContext> context;
    flowlight::FrameConverter<> converter;
    IDirect3DDevice device{nullptr};
    gc::GraphicsCaptureItem item{nullptr};
    gc::Direct3D11CaptureFramePool pool{nullptr};
    gc::GraphicsCaptureSession capture{nullptr};
    std::shared_ptr<std::atomic_bool> closed = std::make_shared<std::atomic_bool>(false);
    SizeInt32 extent{};
    Bytes frame;
    bool fixture, ready{}, pending{};
    LONGLONG ticks{};
    ULONGLONG submittedAt{};

    Video(jlong handle, DWORD pid, DWORD tid, int w, int h, int rate, int bitrate, bool test, bool preferHardware = true, bool hevc = false)
        : width(w), height(h), fps(rate), converter(w,h,rate), frame(w*h*3/2), fixture(test) {
        encoder.openVideo(w, h, fps, bitrate, preferHardware,
            w > 1920 || h > 1920 || w*h > 1920*1080 || fps > 30 || bitrate > 10000000, hevc);
        if (test) return;
        if (!gc::GraphicsCaptureSession::IsSupported()) throw winrt::hresult_not_implemented();
        auto interop = winrt::get_activation_factory<gc::GraphicsCaptureItem, IGraphicsCaptureItemInterop>();
        if (pid) {
            target = reinterpret_cast<HWND>(handle);
            process = pid;
            thread = tid;
            if (!target || status() != 0) throw winrt::hresult_invalid_argument();
            check_hresult(interop->CreateForWindow(target, winrt::guid_of<gc::GraphicsCaptureItem>(),
                                                  winrt::put_abi(item)));
        } else {
            display = reinterpret_cast<HMONITOR>(handle);
            if (!display || status() != 0) throw winrt::hresult_invalid_argument();
            check_hresult(interop->CreateForMonitor(display, winrt::guid_of<gc::GraphicsCaptureItem>(),
                                                   winrt::put_abi(item)));
        }
        item.Closed([flag = closed](auto&&, auto&&) { *flag = true; });
        extent = item.Size();
        check_hresult(D3D11CreateDevice(nullptr, D3D_DRIVER_TYPE_HARDWARE, nullptr,
            D3D11_CREATE_DEVICE_BGRA_SUPPORT, nullptr, 0, D3D11_SDK_VERSION, gpu.put(), nullptr, context.put()));
        check_hresult(CreateDirect3D11DeviceFromDXGIDevice(gpu.as<IDXGIDevice>().get(),
            reinterpret_cast<IInspectable**>(winrt::put_abi(device))));
        pool = gc::Direct3D11CaptureFramePool::CreateFreeThreaded(device,
            dx::DirectXPixelFormat::B8G8R8A8UIntNormalized, 2, extent);
        capture = pool.CreateCaptureSession(item);
        capture.StartCapture();
    }
    ~Video() {
        try { if (capture) capture.Close(); } catch (...) {}
        try { if (pool) pool.Close(); } catch (...) {}
    }
    int status() override {
        if (fixture) return 0;
        if (*closed || !sourcePresent(target ? jlong(target) : jlong(display), process, thread)) return 2;
        if (target) {
            if (IsIconic(target) || !IsWindowVisible(target)) {
                ready = pending = false;
                return 1;
            }
            return 0;
        }
        return 0;
    }

    void poll() override {
        if (status() != 0) { ready = pending = false; return; }
        if (fixture) {
            std::fill(frame.begin()+width*height, frame.end(), BYTE(128));
            for (int y=0; y<height; y++) for (int x=0; x<width; x++)
                frame[y*width+x] = BYTE(32 + ((x + ticks*5) % width)*190/width);
            ready = pending = true;
        } else if (auto image = pool.TryGetNextFrame()) {
            // The pool holds two surfaces. Prefer the latest, but never spin on a busy source.
            if (auto newer = pool.TryGetNextFrame()) {
                image.Close();
                image = std::move(newer);
            }
            auto size = image.ContentSize();
            if (size.Width < 2 || size.Height < 2) { ready = pending = false; return; }
            if (size.Width != extent.Width || size.Height != extent.Height) {
                image.Close();
                extent = size;
                ready = pending = false;
                pool.Recreate(device, dx::DirectXPixelFormat::B8G8R8A8UIntNormalized, 2, extent);
                return;
            }
            auto access = image.Surface().as<::Windows::Graphics::DirectX::Direct3D11::IDirect3DDxgiInterfaceAccess>();
            com_ptr<ID3D11Texture2D> texture;
            check_hresult(access->GetInterface(IID_PPV_ARGS(texture.put())));
            D3D11_TEXTURE2D_DESC desc{};
            texture->GetDesc(&desc);
            if (desc.Width != size.Width || desc.Height != size.Height ||
                desc.Format != DXGI_FORMAT_B8G8R8A8_UNORM) { ready = pending = false; return; }
            converter.read(gpu.get(), context.get(), texture.get(), desc.Width, desc.Height, frame.data());
            ready = pending = true;
        }
        if (ready && status() == 0) {
            // No new WGC frame on a static slide: drain hardware events, but avoid
            // feeding the cached image every tick. Keep a half-second refresh.
            const auto now = GetTickCount64();
            if (!pending && now - submittedAt < 500) {
                if (encoder.events) encoder.pump();
                return;
            }
            // A slide may only change once. If the MFT is busy, retry on the next tick,
            // unless a newer frame supersedes it. Never queue an extra picture.
            if (encoder.submit(frame.data(), DWORD(frame.size()), ticks * 10000000 / fps, 10000000 / fps)) {
                pending = false;
                submittedAt = now;
                ++ticks;
            }
        }
    }
};

struct Sound final : Pipeline {
    com_ptr<IAudioClient> client;
    com_ptr<IAudioCaptureClient> loopback;
    LONGLONG samples{};
    Sound(bool fixture, bool start = true) {
        encoder.openAudio();
        if (fixture) return;
        auto enumerator = winrt::create_instance<IMMDeviceEnumerator>(__uuidof(MMDeviceEnumerator));
        com_ptr<IMMDevice> device;
        check_hresult(enumerator->GetDefaultAudioEndpoint(eRender, eMultimedia, device.put()));
        check_hresult(device->Activate(__uuidof(IAudioClient), CLSCTX_ALL, nullptr, client.put_void()));
        WAVEFORMATEX format{WAVE_FORMAT_PCM, 2, 48000, 192000, 4, 16, 0};
        check_hresult(client->Initialize(AUDCLNT_SHAREMODE_SHARED, AUDCLNT_STREAMFLAGS_LOOPBACK |
            AUDCLNT_STREAMFLAGS_AUTOCONVERTPCM | AUDCLNT_STREAMFLAGS_SRC_DEFAULT_QUALITY,
            1000000, 0, &format, nullptr));
        check_hresult(client->GetService(IID_PPV_ARGS(loopback.put())));
        if (start) check_hresult(client->Start());
    }
    ~Sound() { if (client) client->Stop(); }
    void poll() override {
        UINT32 count = 1024;
        Bytes pcm;
        if (!loopback) {
            pcm.resize(count*4);
            auto values = reinterpret_cast<short*>(pcm.data());
            for (UINT32 i = 0; i < count; ++i)
                values[i*2] = values[i*2+1] = short(1000*sin(6.283185307*440*(samples+i)/48000));
        } else {
            check_hresult(loopback->GetNextPacketSize(&count));
            if (!count) return;
            pcm.resize(count*4);
            BYTE* data{};
            DWORD flags{};
            check_hresult(loopback->GetBuffer(&data, &count, &flags, nullptr, nullptr));
            if (!(flags & AUDCLNT_BUFFERFLAGS_SILENT)) memcpy(pcm.data(), data, count*4);
            check_hresult(loopback->ReleaseBuffer(count));
        }
        encoder.submit(pcm.data(), count*4, samples*10000000/48000, count*10000000LL/48000);
        samples += count;
    }
};
