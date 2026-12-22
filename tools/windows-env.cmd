@echo off
rem Called inside the caller's setlocal. Do not persist development settings.
if not exist "%JAVA_HOME%\include\jni.h" (
  for /f "tokens=2,*" %%A in ('java.exe -XshowSettings:properties -version 2^>^&1 ^| findstr /C:"java.home ="') do set "JAVA_HOME=%%B"
)
if not exist "%JAVA_HOME%\include\win32\jni_md.h" (
  echo FlowLight requires a Windows x64 JDK 25. Check JAVA_HOME or PATH. 1>&2
  exit /b 2
)
if /i "%VSCMD_ARG_TGT_ARCH%"=="x64" if exist "%VCToolsInstallDir%bin\Hostx64\x64\cl.exe" exit /b 0
set "VSWHERE=%ProgramFiles(x86)%\Microsoft Visual Studio\Installer\vswhere.exe"
set "FLOW_VS="
if exist "%VSWHERE%" for /f "usebackq delims=" %%V in (`"%VSWHERE%" -latest -products * -requires Microsoft.VisualStudio.Component.VC.Tools.x86.x64 -property installationPath`) do set "FLOW_VS=%%V"
if not defined FLOW_VS (
  echo Install Visual Studio Build Tools with MSVC x64/x86 and Windows SDK. 1>&2
  exit /b 2
)
call "%FLOW_VS%\Common7\Tools\VsDevCmd.bat" -no_logo -arch=x64 -host_arch=x64
exit /b %errorlevel%
