@echo off
rem Compila el barrido de c camaras (D-31) en Windows (JDK 17+). Usa las clases de protocolo de mainserver-java
rem por -sourcepath. Salida en build\.
rem Uso: compilar.bat            compila
rem      compilar.bat pruebas    compila y corre las pruebas (no necesitan un cluster)
rem      java -cp build barrido.Barrido correr --config cluster.properties --url-base http://IP:8081 [--puntos 3,6,12,24,48]
rem      java -cp build barrido.Barrido resumir --puntos data\barrido\puntos.csv --metricas DIR [--fps 3] [--caida horaMs]
cd /d "%~dp0"
if exist build rmdir /s /q build
mkdir build
javac --release 17 -Xlint:all,-serial -Werror -encoding UTF-8 -sourcepath ..\..\mainserver-java\src\main\java -d build src\barrido\*.java pruebas\barrido\*.java || exit /b 1
echo compilado en build\
if "%~1"=="pruebas" java -cp build barrido.PruebasBarrido
