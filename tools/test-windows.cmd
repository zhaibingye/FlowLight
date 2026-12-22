@echo off
setlocal
call "%~dp0windows-env.cmd"
if errorlevel 1 exit /b 2
cd /d "%~dp0.."
if not exist build\windows mkdir build\windows
cd build\windows
cl.exe /nologo /std:c++20 /EHsc /utf-8 /O2 /MT /permissive- /DUNICODE /D_UNICODE /DNOMINMAX /DWINRT_NO_SOURCE_LOCATION /I"%JAVA_HOME%\include" /I"%JAVA_HOME%\include\win32" ..\..\platform\windows-media\tests\window.cpp /Fe:probe.exe /link dnsapi.lib windowsapp.lib user32.lib gdi32.lib dwmapi.lib d3d11.lib ole32.lib mfplat.lib mfuuid.lib wmcodecdspuuid.lib
exit /b %errorlevel%
