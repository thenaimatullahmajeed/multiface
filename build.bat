@echo off
setlocal
title MultiFace by Naimat - build
cd /d "%~dp0"

echo ============================================
echo   MultiFace by Naimat - Windows build
echo ============================================
echo.

rem ---- 1. Tools. Missing ones are installed once with winget. ----
set NEED_RESTART=0

where cargo >nul 2>nul
if errorlevel 1 (
  echo [1/3] Installing Visual Studio C++ Build Tools ^(about 10 min^)...
  winget install --id Microsoft.VisualStudio.2022.BuildTools -e --accept-package-agreements --accept-source-agreements --override "--quiet --wait --norestart --add Microsoft.VisualStudio.Workload.VCTools --includeRecommended"
  echo [1/3] Installing Rust...
  winget install --id Rustlang.Rustup -e --accept-package-agreements --accept-source-agreements
  set NEED_RESTART=1
)

where node >nul 2>nul
if errorlevel 1 (
  echo [2/3] Installing Node.js...
  winget install --id OpenJS.NodeJS -e --accept-package-agreements --accept-source-agreements
  set NEED_RESTART=1
)

if "%NEED_RESTART%"=="1" (
  echo.
  echo Tools installed. Close this window and run build.bat again.
  pause
  exit /b 0
)

rem libclang (LLVM) is needed to build the WinFsp bindings; CMake and NASM for the crypto library.
if not exist "%ProgramFiles%\LLVM\bin\libclang.dll" (
  echo Installing LLVM ^(libclang^)...
  winget install --id LLVM.LLVM -e --accept-package-agreements --accept-source-agreements
)
where cmake >nul 2>nul
if errorlevel 1 if not exist "%ProgramFiles%\CMake\bin\cmake.exe" (
  echo Installing CMake...
  winget install --id Kitware.CMake -e --accept-package-agreements --accept-source-agreements
)
where nasm >nul 2>nul
if errorlevel 1 if not exist "%ProgramFiles%\NASM\nasm.exe" (
  echo Installing NASM...
  winget install --id NASM.NASM -e --accept-package-agreements --accept-source-agreements
)
set "LIBCLANG_PATH=%ProgramFiles%\LLVM\bin"
set "PATH=%ProgramFiles%\LLVM\bin;%ProgramFiles%\CMake\bin;%ProgramFiles%\NASM;%PATH%"
if not exist "%LIBCLANG_PATH%\libclang.dll" (
  echo LLVM did not install. Install it from https://github.com/llvm/llvm-project/releases and run build.bat again.
  goto :fail
)
rustup default stable >nul 2>nul
rustup target add x86_64-pc-windows-msvc >nul 2>nul
rem Node 25+ no longer ships corepack, so pnpm comes from npm.
where pnpm >nul 2>nul
if errorlevel 1 (
  echo Installing pnpm...
  call npm install -g pnpm@12.26.0 || goto :fail
  set "PATH=%APPDATA%\npm;%PATH%"
)

rem ---- 2. Build. ----
echo [3/3] Installing app packages...
call pnpm install --frozen-lockfile || goto :fail

echo Building proxy helper...
pushd src-tauri
cargo build --bin donut-proxy --target x86_64-pc-windows-msvc --release || (popd & goto :fail)
popd
if not exist src-tauri\binaries mkdir src-tauri\binaries
copy /y src-tauri\target\x86_64-pc-windows-msvc\release\donut-proxy.exe src-tauri\binaries\donut-proxy-x86_64-pc-windows-msvc.exe >nul || goto :fail

echo Downloading Xray helper...
call node src-tauri\download-xray.mjs --target x86_64-pc-windows-msvc || goto :fail

echo Building installer (first time 20-40 min, later much faster)...
call pnpm tauri build --target x86_64-pc-windows-msvc --bundles nsis || goto :fail

if not exist installer mkdir installer
copy /y src-tauri\target\x86_64-pc-windows-msvc\release\bundle\nsis\*-setup.exe installer\ >nul
echo.
echo ============================================
echo   Done! Your setup.exe is in the "installer" folder.
echo ============================================
start "" installer
pause
exit /b 0

:fail
echo.
echo Build failed. Send the red text above to Claude.
pause
exit /b 1
