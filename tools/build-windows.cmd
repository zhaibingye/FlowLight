@echo off
setlocal
call "%~dp0windows-env.cmd"
if errorlevel 1 exit /b 2
cd /d "%~dp0.."
if not exist build\windows mkdir build\windows
cd build\windows
set SRC=..\..\platform\windows-media
set OPT=/nologo /std:c++20 /EHsc /utf-8 /O2 /MT /permissive- /DUNICODE /D_UNICODE /DNOMINMAX /DWINRT_NO_SOURCE_LOCATION
cl.exe %OPT% /LD /I"%JAVA_HOME%\include" /I"%JAVA_HOME%\include\win32" %SRC%\bridge.cpp /Fe:flowlight.dll /link dnsapi.lib windowsapp.lib user32.lib dwmapi.lib d3d11.lib ole32.lib crypt32.lib mfplat.lib mfuuid.lib wmcodecdspuuid.lib
if errorlevel 1 exit /b 1
cl.exe %OPT% %SRC%\launcher.cpp /Fe:FlowLight.exe /link /subsystem:windows user32.lib
exit /b %errorlevel%
