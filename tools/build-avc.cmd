@echo off
setlocal
cd /d "%~dp0.."
call tools\windows-env.cmd
if errorlevel 1 exit /b 2
if exist local.properties for /f "usebackq tokens=1,* delims==" %%A in ("local.properties") do if "%%A"=="sdk.dir" set "ANDROID_HOME=%%B"
if not defined NDK if not defined ANDROID_HOME (
  echo Set sdk.dir in local.properties or ANDROID_HOME. 1>&2
  exit /b 2
)
if not defined GIT_BASH set "GIT_BASH=%ProgramFiles%\Git\bin\bash.exe"
if not exist "%GIT_BASH%" (
  echo Set GIT_BASH to the full path of Git's bin\bash.exe. 1>&2
  exit /b 2
)
if not defined FFSRC set "FFSRC=%USERPROFILE%\develop\FlowLight\ffmpeg-9.1"
if not defined AVC_BUILD set "AVC_BUILD=%USERPROFILE%\develop\FlowLight\avc-91-r30"
if not defined MAKE if exist "%USERPROFILE%\develop\FlowLight\make-4.4.1-3\usr\bin\make.exe" set "MAKE=%USERPROFILE%\develop\FlowLight\make-4.4.1-3\usr\bin\make.exe"
"%GIT_BASH%" tools/build-avc.sh
exit /b %errorlevel%
