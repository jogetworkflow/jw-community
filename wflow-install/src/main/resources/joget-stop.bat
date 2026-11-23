@ECHO OFF

REM Stop MariaDB
ECHO == Stopping MariaDB ==
ECHO.
CALL .\mariadb-stop.bat
ECHO.

REM Stop Tomcat
set JAVA_HOME=.\jre21.0.13.1_2
set CATALINA_HOME=.\apache-tomcat-11.0.27
ECHO == Stopping Tomcat from %CATALINA_HOME% ==
ECHO.
%CATALINA_HOME%\bin\shutdown.bat

ECHO.
ECHO Shutdown initiated. Please close the Tomcat console window to complete shutdown.
PAUSE
