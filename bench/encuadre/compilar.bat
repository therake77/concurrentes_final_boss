@echo off
rem Compila la medicion del encuadre en Windows (JDK 17+). Usa Detector e ImagenGris de mainserver-java por
rem -sourcepath. Salida en build\.
rem Uso: compilar.bat            compila
rem      compilar.bat pruebas    compila y corre las pruebas (no necesitan la biblioteca del detector)
rem      java --enable-native-access=ALL-UNNAMED -cp build encuadre.MedirEncuadre --lib detector.dll --modelo detector.cubw --celeba img_align_celeba
cd /d "%~dp0"
if exist build rmdir /s /q build
mkdir build
javac --release 17 -Xlint:all,-serial -Werror -encoding UTF-8 -sourcepath ..\..\mainserver-java\src\main\java -d build src\encuadre\*.java pruebas\encuadre\*.java || exit /b 1
echo compilado en build\
if "%~1"=="pruebas" java -cp build encuadre.PruebasEncuadre
