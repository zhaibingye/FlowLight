#include <jni.h>
#include <winsock2.h>
#include <windows.h>
#include <winrt/base.h>
#include <winrt/Windows.Foundation.h>
#include "encoder.h"
#include "capture.h"
#include "discovery.h"

#define METHOD(type,name) extern "C" JNIEXPORT type JNICALL Java_io_github_zhaibingye_flowlight_desktop_WinNative_##name
#define FAILED_CALL(fallback) catch (...) { char msg[32]; sprintf_s(msg, "Windows 0x%08X", unsigned(winrt::to_hresult().value)); env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), msg); return fallback; }

static jbyteArray bytes(JNIEnv* env, const BYTE* from, DWORD size) {
    auto result = env->NewByteArray(size);
    if (result) env->SetByteArrayRegion(result, 0, size, reinterpret_cast<const jbyte*>(from));
    return result;
}
METHOD(jlong, video)(JNIEnv* env, jobject, jlong handle, jint pid, jint tid, jint width, jint height,
                      jint fps, jint bitrate, jboolean test, jboolean hardware, jboolean hevc) try {
    return reinterpret_cast<jlong>(new Video(handle, pid, tid, width, height, fps, bitrate, test, hardware, hevc));
} FAILED_CALL(0)
METHOD(jboolean, hardware)(JNIEnv*, jobject, jlong ptr) {
    return reinterpret_cast<Pipeline*>(ptr)->encoder.events != nullptr;
}
METHOD(jboolean, gpuConversion)(JNIEnv*, jobject, jlong ptr) {
    return reinterpret_cast<Video*>(ptr)->converter.usingGpu();
}
METHOD(jlong, busyDrops)(JNIEnv*, jobject, jlong ptr) {
    return static_cast<jlong>(reinterpret_cast<Pipeline*>(ptr)->encoder.busyDrops);
}
METHOD(jboolean, requestKeyframe)(JNIEnv*, jobject, jlong ptr) try {
    return reinterpret_cast<Pipeline*>(ptr)->encoder.requestKeyframe();
} catch (...) { return false; }
METHOD(jboolean, setBitrate)(JNIEnv* env, jobject, jlong ptr, jint bitrate) try {
    return reinterpret_cast<Pipeline*>(ptr)->encoder.setBitrate(bitrate);
} FAILED_CALL(false)
// Probe an exact NV12 -> H.264 or HEVC Main combination without acquiring a capture item.
METHOD(jboolean, supportsVideo)(JNIEnv*, jobject, jint w, jint h, jint fps, jint bitrate, jboolean hevc) try {
    Apartment apartment;
    Encoder encoder;
    encoder.openVideo(w, h, fps, bitrate, true, true, hevc);
    return encoder.events != nullptr;
} catch (...) { return false; }

METHOD(jlong, audio)(JNIEnv* env, jobject, jboolean test) try {
    return reinterpret_cast<jlong>(new Sound(test));
} FAILED_CALL(0)
METHOD(jint, status)(JNIEnv*, jobject, jlong ptr) { return reinterpret_cast<Pipeline*>(ptr)->status(); }
METHOD(jboolean, sourcePresent)(JNIEnv*, jobject, jlong handle, jint pid, jint tid) {
    return Video::sourcePresent(handle, pid, tid);
}
METHOD(void, release)(JNIEnv*, jobject, jlong ptr) { delete reinterpret_cast<Pipeline*>(ptr); }
METHOD(jbyteArray, poll)(JNIEnv* env, jobject, jlong ptr) try {
    auto p = reinterpret_cast<Pipeline*>(ptr);
    auto& queue = p->encoder.output;
    if (queue.empty()) p->poll();
    if (queue.empty()) return nullptr;
    auto& data = queue.front();
    auto result = bytes(env, data.data(), DWORD(data.size()));
    queue.pop_front();
    return result;
} FAILED_CALL(nullptr)

using Sources = std::vector<std::wstring>;
// An explicit one-shot local preview. No filesystem access, no fallback source.
METHOD(jbyteArray, preview)(JNIEnv* env, jobject, jlong handle, jint pid, jint tid) try {
    Video video(handle, pid, tid, 480, 270, 30, 800000, false, false);
    for (int i = 0; i < 55; ++i) {
        video.poll();
        if (video.status() != 0) return nullptr;
        if (video.ready) return bytes(env, video.frame.data(), DWORD(video.frame.size()));
        Sleep(25);
    }
    return nullptr;
} FAILED_CALL(nullptr)

static std::wstring prefix(HANDLE value, DWORD pid, DWORD tid, RECT bounds) {
    auto monitor = pid ? MonitorFromWindow(static_cast<HWND>(value), MONITOR_DEFAULTTONEAREST)
                       : static_cast<HMONITOR>(value);
    MONITORINFOEXW info{};
    info.cbSize = sizeof(info);
    DEVMODEW mode{};
    mode.dmSize = sizeof(mode);
    auto hz = GetMonitorInfoW(monitor, &info) && EnumDisplaySettingsExW(info.szDevice,
        ENUM_CURRENT_SETTINGS, &mode, 0) && mode.dmDisplayFrequency > 1 ? mode.dmDisplayFrequency : 30;
    return std::to_wstring(reinterpret_cast<INT_PTR>(value)) + L"|" + std::to_wstring(pid) +
        L"|" + std::to_wstring(tid) + L"|" + std::to_wstring(bounds.right-bounds.left) +
        L"|" + std::to_wstring(bounds.bottom-bounds.top) + L"|" + std::to_wstring(hz) + L"|";
}
static BOOL CALLBACK monitor(HMONITOR h, HDC, LPRECT, LPARAM ref) {
    MONITORINFOEXW info{};
    info.cbSize = sizeof(info);
    if (GetMonitorInfoW(h, &info)) {
        auto& list = *reinterpret_cast<Sources*>(ref);
        auto line = prefix(h, 0, 0, info.rcMonitor) + info.szDevice;
        if (info.dwFlags & MONITORINFOF_PRIMARY) list.insert(list.begin(), line);
        else list.push_back(line);
    }
    return TRUE;
}
static BOOL CALLBACK window(HWND h, LPARAM ref) {
    DWORD pid{}, cloaked{};
    DWORD tid = GetWindowThreadProcessId(h, &pid);
    if (pid == GetCurrentProcessId() || !IsWindowVisible(h) || IsIconic(h) ||
        h == GetShellWindow() || (GetWindowLongPtrW(h, GWL_EXSTYLE) & WS_EX_TOOLWINDOW)) return TRUE;
    DwmGetWindowAttribute(h, DWMWA_CLOAKED, &cloaked, sizeof(cloaked));
    wchar_t title[256];
    RECT bounds;
    if (!cloaked && GetWindowTextW(h, title, 256) && GetWindowRect(h, &bounds)
        && bounds.right > bounds.left && bounds.bottom > bounds.top)
        reinterpret_cast<Sources*>(ref)->push_back(prefix(h, pid, tid, bounds) + title);
    return TRUE;
}
METHOD(jobjectArray, sources)(JNIEnv* env, jobject, jboolean windows) try {
    Sources list;
    auto previous = SetThreadDpiAwarenessContext(DPI_AWARENESS_CONTEXT_PER_MONITOR_AWARE_V2);
    if (windows) EnumWindows(window, LPARAM(&list));
    else EnumDisplayMonitors(nullptr, nullptr, monitor, LPARAM(&list));
    if (previous) SetThreadDpiAwarenessContext(previous);
    auto array = env->NewObjectArray(jsize(list.size()), env->FindClass("java/lang/String"), nullptr);
    for (jsize i = 0; i < list.size(); ++i) {
        auto name = env->NewString(reinterpret_cast<const jchar*>(list[i].data()), jsize(list[i].size()));
        env->SetObjectArrayElement(array, i, name);
        env->DeleteLocalRef(name);
    }
    return array;
} FAILED_CALL(nullptr)

using DnsHandle = flowlight::DnsOperation::Handle;
METHOD(jlong, dnsOpen)(JNIEnv* env, jobject, jint index, jstring service) try {
    std::wstring name;
    if (service) {
        auto length = env->GetStringLength(service);
        if (length < 1 || length > 255) return 0;
        name.resize(length);
        env->GetStringRegion(service, 0, length, reinterpret_cast<jchar*>(name.data()));
    }
    auto handle = std::make_unique<DnsHandle>();
    *handle = flowlight::DnsOperation::start(index, name);
    return *handle ? reinterpret_cast<jlong>(handle.release()) : 0;
} FAILED_CALL(0)
METHOD(jobjectArray, dnsNext)(JNIEnv* env, jobject, jlong ptr) try {
    std::vector<std::wstring> row;
    if (!(*reinterpret_cast<DnsHandle*>(ptr))->next(row)) return nullptr;
    auto array = env->NewObjectArray(jsize(row.size()), env->FindClass("java/lang/String"), nullptr);
    if (!array) return nullptr;
    for (jsize i=0; i<row.size(); ++i) {
        auto field = env->NewString(reinterpret_cast<const jchar*>(row[i].data()), jsize(row[i].size()));
        if (!field) return nullptr;
        env->SetObjectArrayElement(array, i, field);
        env->DeleteLocalRef(field);
    }
    return array;
} FAILED_CALL(nullptr)
METHOD(void, dnsClose)(JNIEnv*, jobject, jlong ptr) {
    std::unique_ptr<DnsHandle> handle(reinterpret_cast<DnsHandle*>(ptr));
    if (handle) (*handle)->close();
}

METHOD(jbyteArray, protect)(JNIEnv* env, jobject, jbyteArray value, jboolean seal) try {
    Bytes data(env->GetArrayLength(value));
    env->GetByteArrayRegion(value, 0, jsize(data.size()), reinterpret_cast<jbyte*>(data.data()));
    DATA_BLOB src{DWORD(data.size()), data.data()}, dest{};
    BOOL ok = seal ? CryptProtectData(&src, nullptr, nullptr, nullptr, nullptr, CRYPTPROTECT_UI_FORBIDDEN, &dest)
                   : CryptUnprotectData(&src, nullptr, nullptr, nullptr, nullptr, CRYPTPROTECT_UI_FORBIDDEN, &dest);
    SecureZeroMemory(data.data(), data.size());
    if (!ok) throw winrt::hresult_access_denied();
    auto result = bytes(env, dest.pbData, dest.cbData);
    SecureZeroMemory(dest.pbData, dest.cbData);
    LocalFree(dest.pbData);
    return result;
} FAILED_CALL(nullptr)

METHOD(jboolean, hotkey)(JNIEnv*, jobject, jint id, jint key) {
    if (!key) return UnregisterHotKey(nullptr, id);
    return RegisterHotKey(nullptr, id, MOD_CONTROL | MOD_ALT | MOD_NOREPEAT, key);
}
METHOD(jint, command)(JNIEnv*, jobject) {
    MSG m{};
    return PeekMessageW(&m, nullptr, WM_HOTKEY, WM_HOTKEY, PM_REMOVE) ? jint(m.wParam) : 0;
}
