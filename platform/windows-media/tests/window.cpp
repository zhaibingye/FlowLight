// Only capture this process's synthetic, off-desktop, non-activating target.
#include <jni.h>
#include <winsock2.h>
#include <windows.h>
#include <winrt/base.h>
#include <winrt/Windows.Foundation.h>
#include "../encoder.h"
#include "../capture.h"
#include "../discovery.h"
#include "conversion.h"
#include <cstdio>

// Layered bitmap keeps test content available even when GDI clips offscreen windows.
static bool paint(HWND h, bool flip = false) {
    BITMAPINFO bitmap{};
    bitmap.bmiHeader.biSize = sizeof(BITMAPINFOHEADER);
    bitmap.bmiHeader.biWidth = 640;
    bitmap.bmiHeader.biHeight = -360;
    bitmap.bmiHeader.biPlanes = 1;
    bitmap.bmiHeader.biBitCount = 32;
    auto dc = CreateCompatibleDC(nullptr);
    void* data{};
    auto image = CreateDIBSection(dc, &bitmap, DIB_RGB_COLORS, &data, nullptr, 0);
    if (!image || !data) return false;
    auto old = SelectObject(dc, image);
    for (int i = 0; i < 640*360; ++i) static_cast<DWORD*>(data)[i] =
        ((i % 640 < 320) != flip ? 0xffffffff : 0xff000000);
    SIZE size{640,360};
    POINT origin{};
    BLENDFUNCTION blend{AC_SRC_OVER, 0, 255, AC_SRC_ALPHA};
    BOOL ok = UpdateLayeredWindow(h, nullptr, nullptr, &size, dc, &origin, 0, &blend, ULW_ALPHA);
    SelectObject(dc, old);
    DeleteObject(image);
    DeleteDC(dc);
    return ok;
}
static void dispatch() {
    MSG m;
    while (PeekMessage(&m, nullptr, 0, 0, PM_REMOVE)) {
        TranslateMessage(&m);
        DispatchMessage(&m);
    }
    Sleep(15);
}
static bool sample(Video& v) {
    for (int i = 0; i < 100; ++i) {
        if (i % 5 == 0) {
            if (!paint(v.target)) return false;
            GdiFlush();
            DwmFlush();
        }
        dispatch();
        v.poll();
        if (v.ready && v.frame[180*640+160] > 200 && v.frame[180*640+480] < 40) return true;
    }
    printf("ready %d status %d size %d x %d luma %d %d\n", v.ready, v.status(),
        v.extent.Width, v.extent.Height, v.frame[180*640+160], v.frame[180*640+480]);
    return false;
}
int main(int argc, char** argv) try {
    if (argc == 2 && strcmp(argv[1], "--dns") == 0) {
        using flowlight::DnsOperation;
        using Row = std::vector<std::wstring>;
        wchar_t name[] = L"合成会议室._flowlight._tcp.local";
        DNS_RECORD ptr{};
        ptr.wType = DNS_TYPE_PTR;
        ptr.Data.PTR.pNameHost = name;
        ptr.dwTtl = 120;
        if (DnsOperation::browseEvent(ptr) != Row{L"+", name}) return 14;
        ptr.dwTtl = 0;
        if (DnsOperation::browseEvent(ptr) != Row{L"-", name}) return 15;
        ptr.wType = DNS_TYPE_A;
        if (!DnsOperation::browseEvent(ptr).empty()) return 16;
        const wchar_t* keys[] = {L"v", L"id", L"busy"};
        const wchar_t* values[] = {L"1", L"bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb", L"0"};
        BYTE bytes[] = {192,168,3,14};
        IP4_ADDRESS ip{};
        memcpy(&ip, bytes, sizeof(ip));
        // Construct a local DNSAPI object only. Never register or broadcast a test receiver.
        auto service = DnsServiceConstructInstance(name, L"synthetic.local", &ip, nullptr,
            61432, 0, 0, 3, keys, values);
        if (!service) return 17;
        auto fields = DnsOperation::fields(*service);
        DnsServiceFreeInstance(service);
        if (fields != Row{L"192.168.3.14", L"61432", L"v", L"1", L"id", values[1], L"busy", L"0"}) return 18;
        puts("DNSAPI synthetic PTR, goodbye, address, port and TXT fields verified");
        return 0;
    }
    if (argc == 2 && strcmp(argv[1], "--conversion") == 0) return ConversionProbe().test();
    if (argc == 2 && strcmp(argv[1], "--modes") == 0) {
        setvbuf(stdout, nullptr, _IONBF, 0);
        struct Mode { int w,h,fps,bitrate; };
        for (auto m : {Mode{1920,1080,120,24883200}, Mode{2560,1440,60,22118400},
                       Mode{3840,2160,60,49766400}, Mode{3840,2160,120,80000000}}) {
            try {
                Video v(0, 0, 0, m.w, m.h, m.fps, m.bitrate, true);
                const auto pixels = m.w * m.h;
                std::fill(v.frame.begin() + pixels, v.frame.end(), BYTE(128));
                for (int i=0; i<pixels; ++i) v.frame[i] = BYTE(28 + (i % m.w) * 192 / m.w);
                unsigned pictures = 0;
                bool idr = false;
                unsigned inputs = 0;
                auto collect = [&] {
                    v.encoder.pump();
                    for (auto& bytes : v.encoder.output) {
                        for (size_t i = 0; i + 3 < bytes.size(); ++i) {
                            if (bytes[i] || bytes[i+1] || bytes[i+2] != 1) continue;
                            auto type = bytes[i+3] & 31;
                            if (type == 1 || type == 5) {
                                if (type == 5) idr = true;
                                ++pictures;
                                break;
                            }
                        }
                    }
                    v.encoder.output.clear();
                };
                const auto start = GetTickCount64();
                // Run without capture or scheduling overhead. Stop after 60 accepted inputs.
                while (pictures < 60 && GetTickCount64()-start < 4500) {
                    collect();
                    if (inputs < 60 && v.encoder.inputCredit) {
                        memset(v.frame.data() + (inputs * 9 % m.h) * m.w, 230, m.w);
                        v.encoder.submit(v.frame.data(), DWORD(v.frame.size()), inputs*10000000LL/m.fps, 10000000/m.fps);
                        ++inputs;
                    } else SwitchToThread(); // Only in this unpaced encoder benchmark.
                }
                printf("%dx%d@%d HW=%d input=%u pictures=%u IDR=%d ms=%llu\n", m.w, m.h, m.fps,
                    !!v.encoder.events, inputs, pictures, idr, GetTickCount64()-start);
                if (pictures != 60 || !idr) return 1;
            } catch (const winrt::hresult_error& error) {
                printf("%dx%d@%d unavailable %08X\n", m.w, m.h, m.fps, unsigned(error.code().value));
            }
        }
        return 0;
    }
    if (argc == 2 && strcmp(argv[1], "--encoder") == 0) {
        for (bool hw : {true, false}) {
            Video v(0, 0, 0, 1280, 720, 30, 3000000, true, hw);
            unsigned samples = 0;
            bool bitrate = false;
            for (int i=0; i<60; ++i) {
                if (i == 30) bitrate = v.encoder.setBitrate(2000000);
                v.poll();
                while (!v.encoder.output.empty()) {
                    const auto& unit = v.encoder.output.front();
                    if (samples == 0 && unit.size() >= 5)
                        printf("first bytes %02X %02X %02X %02X %02X\n", unit[0], unit[1], unit[2], unit[3], unit[4]);
                    samples++;
                    v.encoder.output.pop_front();
                }
                Sleep(30);
            }
            printf("preferHW=%d hardware=%d samples=%u updated=%d\n", hw, !!v.encoder.events, samples, bitrate);
            if (samples < 10) return 8;
        }
        return 0;
    }
    SetThreadDpiAwarenessContext(DPI_AWARENESS_CONTEXT_PER_MONITOR_AWARE_V2);
    WNDCLASS wc{};
    wc.lpfnWndProc = DefWindowProcW;
    wc.hInstance = GetModuleHandle(nullptr);
    wc.lpszClassName = L"FlowLightProbe";
    if (!RegisterClass(&wc)) return 1;
    auto h = CreateWindowEx(WS_EX_NOACTIVATE | WS_EX_TOOLWINDOW | WS_EX_LAYERED, wc.lpszClassName, L"FlowLight test",
        WS_POPUP, GetSystemMetrics(SM_XVIRTUALSCREEN)-900, 0, 640, 360,
        nullptr, nullptr, wc.hInstance, nullptr);
    if (!h || !paint(h)) return 2;
    ShowWindow(h, SW_HIDE);
    SetWindowPos(h, nullptr, 0, 0, 0, 0, SWP_NOMOVE|SWP_NOSIZE|SWP_NOACTIVATE|SWP_SHOWWINDOW);
    UpdateWindow(h);
    if (argc == 2 && strcmp(argv[1], "--stream") == 0) {
        printf("%lld %lu %lu\n", jlong(h), GetCurrentProcessId(), GetCurrentThreadId());
        fflush(stdout);
        auto start = GetTickCount64();
        bool minimized = false;
        while (GetTickCount64() - start < 16000) {
            const auto elapsed = GetTickCount64() - start;
            const bool pause = elapsed >= 9500 && elapsed < 11300;
            if (pause != minimized) {
                ShowWindow(h, pause ? SW_SHOWMINNOACTIVE : SW_SHOWNOACTIVATE);
                minimized = pause;
            }
            if (!pause) paint(h);
            dispatch();
        }
        DestroyWindow(h);
        return 0;
    }
    Video v(jlong(h), GetCurrentProcessId(), GetCurrentThreadId(), 640, 360, 30, 1500000, false);
    if (!sample(v)) return 3;
    printf("WGC verified pattern, conversion=%s\n", v.converter.usingGpu() ? "GPU" : "CPU");
    if (argc == 2 && strcmp(argv[1], "--slides") == 0) {
        fflush(stdout);
        const auto start = GetTickCount64();
        const auto before = v.ticks;
        while (GetTickCount64() - start < 300000) {
            dispatch();
            Sleep(17);
            v.poll();
            v.encoder.output.clear();
            if (!v.ready || v.status()) return 10;
        }
        const auto changed = GetTickCount64();
        const auto idle = v.ticks - before;
        if (!paint(h, true)) return 11;
        GdiFlush();
        do {
            dispatch();
            v.poll();
            if (v.ready && !v.pending && v.frame[180*640+160] < 40 && v.frame[180*640+480] > 200) {
                printf("stillMs=%llu accepted=%lld flipToInputMs=%llu\n",
                       changed-start, idle, GetTickCount64()-changed);
                DestroyWindow(h);
                return 0;
            }
        } while (GetTickCount64() - changed < 2000);
        return 12;
    }
    ShowWindow(h, SW_SHOWMINNOACTIVE);
    dispatch();
    v.poll();
    if (v.status() != 1 || v.ready) return 4;
    puts("minimize paused");
    ShowWindow(h, SW_SHOWNOACTIVATE);
    InvalidateRect(h, nullptr, FALSE);
    UpdateWindow(h);
    if (v.status() != 0 || !sample(v)) return 5;
    puts("restore verified pattern");
    DestroyWindow(h);
    dispatch();
    if (v.status() != 2) return 6;
    puts("closed");
    Sound format(false, false);
    puts("WASAPI format initialized without starting capture");
    return 0;
} catch (const winrt::hresult_error& e) {
    printf("HRESULT %08X\n", unsigned(e.code().value));
    return 7;
}
