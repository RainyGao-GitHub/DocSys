@echo off
rem DocSys 开发环境构建脚本（Windows 入口，调用 Git Bash 执行 setup-env.sh）
setlocal

set "BASH="
where bash >nul 2>&1 && set "BASH=bash"
if not defined BASH if exist "%ProgramFiles%\Git\bin\bash.exe" set "BASH=%ProgramFiles%\Git\bin\bash.exe"

if not defined BASH (
  echo [FAIL] 未找到 bash，请安装 Git for Windows: https://git-scm.com/download/win
  pause
  exit /b 1
)

"%BASH%" "%~dp0setup-env.sh" %*
set "RC=%ERRORLEVEL%"
echo.
pause
exit /b %RC%
