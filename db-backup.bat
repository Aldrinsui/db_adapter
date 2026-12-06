@echo off
setlocal
set ROOT_DIR=%~dp0
set JAR_PATH=%ROOT_DIR%build\db-backup.jar

if not exist "%JAR_PATH%" (
    if not exist "%ROOT_DIR%build\classes" mkdir "%ROOT_DIR%build\classes"
    dir /s /B "%ROOT_DIR%src\main\java\*.java" > "%ROOT_DIR%build\sources.txt"
    javac --release 17 -encoding UTF-8 -d "%ROOT_DIR%build\classes" @"%ROOT_DIR%build\sources.txt"
    if errorlevel 1 exit /b %errorlevel%
    jar --create --file "%JAR_PATH%" --main-class com.dbbackup.Main -C "%ROOT_DIR%build\classes" .
    del "%ROOT_DIR%build\sources.txt"
)

java -jar "%JAR_PATH%" %*
