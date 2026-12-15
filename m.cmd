@echo off
setlocal
set "JAVA_HOME=D:\jdk25"
call "%~dp0mvnw.cmd" %*
exit /b %ERRORLEVEL%
