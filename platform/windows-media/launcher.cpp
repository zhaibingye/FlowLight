#include <windows.h>
#include <filesystem>
#include <string>

namespace fs = std::filesystem;
// Never follow a redirected data directory into the Windows profile or another drive.
static void localDirectory(const fs::path& path) {
    fs::create_directory(path);
    DWORD attributes = GetFileAttributesW(path.c_str());
    if (attributes == INVALID_FILE_ATTRIBUTES || (attributes & FILE_ATTRIBUTE_REPARSE_POINT) ||
        !(attributes & FILE_ATTRIBUTE_DIRECTORY)) throw 1;
}

int WINAPI wWinMain(HINSTANCE, HINSTANCE, PWSTR args, int) try {
    std::wstring path(32768, L'\0');
    DWORD length = GetModuleFileNameW(nullptr, path.data(), DWORD(path.size()));
    if (!length || length >= path.size()) return 1;
    path.resize(length);
    auto root = fs::path(path).parent_path();
    const bool check = std::wstring(args) == L"--check-ui";
    for (auto file : {L"bin/FlowLight.exe", L"flowlight.dll", L"bin/app/FlowLight.cfg", L"bin/runtime/bin/server/jvm.dll",
                      L"bin/runtime/lib/modules", L"bin/app/skiko-windows-x64.dll", L"bin/app/icudtl.dat"}) {
        std::error_code error;
        if (!fs::is_regular_file(root / file, error)) {
            if (!check) MessageBoxW(nullptr, L"便携包缺少必要文件或无法读取。请将整个压缩包解压到新目录，再从最外层启动流光。",
                                    L"FlowLight", MB_ICONERROR);
            return 2;
        }
    }
    auto data = root / "data";
    localDirectory(data);
    for (auto name : {L"temp", L"cache", L"logs", L"config", L"security"}) {
        auto dir = data / name;
        localDirectory(dir);
        wchar_t test[MAX_PATH];
        if (!GetTempFileNameW(dir.c_str(), L"fl", 0, test) || !DeleteFileW(test)) throw 1;
    }
    for (auto key : {L"TEMP", L"TMP"})
        if (!SetEnvironmentVariableW(key, (data / "temp").c_str())) throw 1;
    // Keep inherited JVM flags from redirecting portable paths. Only this process and its child are affected.
    for (auto key : {L"JAVA_TOOL_OPTIONS", L"_JAVA_OPTIONS", L"JDK_JAVA_OPTIONS"})
        if (!SetEnvironmentVariableW(key, nullptr) && GetLastError() != ERROR_ENVVAR_NOT_FOUND) throw 1;
    auto exe = root / "bin" / "FlowLight.exe";
    // The launcher only accepts the built-in diagnostic flag, never arbitrary JVM options.
    std::wstring command = L"\"" + exe.wstring() + L"\"";
    if (check) command += L" --check-ui";
    STARTUPINFOW start{sizeof(start)};
    PROCESS_INFORMATION process{};
    if (!CreateProcessW(exe.c_str(), command.data(), nullptr, nullptr, FALSE, 0, nullptr,
                        root.c_str(), &start, &process)) {
        if (!check) MessageBoxW(nullptr, L"无法启动流光，请完整解压便携包。", L"FlowLight", MB_ICONERROR);
        return 2;
    }
    CloseHandle(process.hThread);
    WaitForSingleObject(process.hProcess, INFINITE);
    DWORD result = 1;
    GetExitCodeProcess(process.hProcess, &result);
    CloseHandle(process.hProcess);
    return result;
} catch (...) {
    if (std::wstring(args) != L"--check-ui")
        MessageBoxW(nullptr, L"无法写入程序目录。请完整解压到可写的本地文件夹，避免重定向 data 目录。", L"FlowLight", MB_ICONERROR);
    return 3;
}
