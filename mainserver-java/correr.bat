@echo off
rem Arranca una instancia de MainServer (mainserver.node.Main) en Windows con los argumentos recibidos. Las rutas
rem relativas de --config y --data se resuelven desde la carpeta en la que se llama al script.
rem   correr.bat --config ARCHIVO --id N --algorithm ALGORITMO --run CORRIDA --data CARPETA
rem   (ALGORITMO: vr, tendermint, narwhal o hotstuff)
rem Hilos del detector: la biblioteca en Rust lee DETECTOR_HILOS al crear cada handle y Java no puede cambiarla
rem una vez arrancado. Cada camara ya tiene su propio hilo, asi que por defecto se usa 1 hilo por llamada.
rem Se respeta un valor ya definido (por ejemplo DETECTOR_HILOS=4 en una instancia con una sola camara).
setlocal
set "DIR=%~dp0"
if not defined DETECTOR_HILOS set "DETECTOR_HILOS=1"
if not exist "%DIR%build\classes" mkdir "%DIR%build\classes"
rem Lista de fuentes entre comillas y con barras normales (rutas con espacios; javac trata la barra invertida
rem como escape dentro de comillas). La expansion retardada solo se activa aqui para no alterar los argumentos
rem que llevan "!". Una ruta del repositorio con "!" no esta soportada.
setlocal enabledelayedexpansion
(for /r "%DIR%src\main\java" %%f in (*.java) do (set "p=%%~f" & echo "!p:\=/!")) > "%DIR%build\fuentes.txt"
endlocal
javac --release 17 -Xlint:all,-serial -encoding UTF-8 -d "%DIR%build\classes" "@%DIR%build\fuentes.txt"
if errorlevel 1 exit /b 1
java --enable-native-access=ALL-UNNAMED -cp "%DIR%build\classes" mainserver.node.Main %*
