@echo off
cd /d "%~dp0"
where py >nul 2>nul
if errorlevel 1 (
  echo Python is not installed. Install it from https://www.python.org/downloads/ and tick "Add python.exe to PATH".
  pause
  exit /b 1
)
py -3 -c "import secondhand_agent, rembg, telegram, anthropic, bidi, PIL, playwright" >nul 2>nul
if errorlevel 1 (
  echo Installing, this can take a few minutes...
  py -3 -m pip install -e . > install.log 2>&1
  py -3 -c "import secondhand_agent, rembg, telegram, anthropic, bidi, PIL, playwright" >nul 2>nul
  if errorlevel 1 (
    echo INSTALL FAILED. Details saved to install.log
    pause
    exit /b 1
  )
)
2>nul (>>bot.log echo.) || (
  echo The bot is already running in another window. Use that window, or close it first.
  pause
  exit /b 1
)
echo The bot is running. Leave this window open. Close it to stop. Log: bot.log
py -3 -m secondhand_agent.main > bot.log 2>&1
echo.
echo The bot stopped. Last lines of bot.log:
powershell -NoProfile -Command "Get-Content bot.log -Tail 15"
pause
