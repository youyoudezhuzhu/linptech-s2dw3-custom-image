@echo off
chcp 65001 >nul
cd /d %~dp0
where python >nul 2>&1 && python server.py || py -3 server.py
pause
