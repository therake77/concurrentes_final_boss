@echo off
rem Entrenamiento completo del detector (D-33): ronda 1, mineria de falsos positivos, ronda 2 y evaluacion.
rem
rem   ronda-completa.bat <carpeta de datos externa> <carpeta de salida> ["arquitectura"]
rem
rem La carpeta externa tiene datasets\, descargas\wider\ y validacion\particion.json (los datasets y la particion
rem los escribe compilar.bat preparar; ver ronda-completa.sh).
rem Variables: EPOCAS (30), HILOS (8), SEMILLA (1).
setlocal
if "%~2"=="" (
  echo uso: %0 ^<carpeta de datos^> ^<carpeta de salida^> ["arquitectura"]
  exit /b 2
)
set DATOS=%~f1
set SALIDA=%~f2
set ARQUITECTURA=%~3
if "%ARQUITECTURA%"=="" set ARQUITECTURA=c16k3,p2,c32k4,p2,f,l64,l2
if "%EPOCAS%"=="" set EPOCAS=30
if "%HILOS%"=="" set HILOS=8
if "%SEMILLA%"=="" set SEMILLA=1
cd /d "%~dp0"
call compilar.bat >nul || exit /b 1
if not exist "%SALIDA%" mkdir "%SALIDA%"
set CLASES=%SALIDA%\clases
if exist "%CLASES%" rmdir /s /q "%CLASES%"
xcopy /e /i /q build\clases "%CLASES%" >nul || exit /b 1
set J=java -Xmx4g -XX:+UseParallelGC -Djava.awt.headless=true -cp "%CLASES%"
set ANOTACIONES=%DATOS%\descargas\wider\wider_face_split\wider_face_train_bbx_gt.txt
set IMAGENES=%DATOS%\descargas\wider\WIDER_train\images
set PARTICION=%DATOS%\validacion\particion.json
set COMUN=--entrenamiento "%DATOS%\datasets\det-entrenamiento.cubs" --validacion "%DATOS%\datasets\det-validacion.cubs" --arquitectura "%ARQUITECTURA%" --epocas %EPOCAS% --zoom 0.1 --hilos %HILOS% --semilla %SEMILLA%

echo == ronda 1
%J% detector.entrenamiento.Entrenar %COMUN% --salida "%SALIDA%\ronda1" || exit /b 1
echo == mineria
%J% detector.entrenamiento.Minar --modelo "%SALIDA%\ronda1\detector.cubw" --anotaciones "%ANOTACIONES%" --imagenes "%IMAGENES%" --particion "%PARTICION%" --excluir validacion --salida "%SALIDA%\negativos-minados.cubs" --maximo 40000 --por-imagen 12 --hilos %HILOS% || exit /b 1
echo == ronda 2
%J% detector.entrenamiento.Entrenar %COMUN% --mineria "%SALIDA%\negativos-minados.cubs" --negativos-por-positivo 4 --salida "%SALIDA%\ronda2" --modelo "%SALIDA%\detector.cubw" || exit /b 1
for %%M in (ronda1\detector.cubw detector.cubw) do (
  echo == evaluacion de %%M
  %J% detector.entrenamiento.Evaluar --modelo "%SALIDA%\%%M" --anotaciones "%ANOTACIONES%" --imagenes "%IMAGENES%" --particion "%PARTICION%" --parte validacion --escalar 640x480 --caras 1-5 --hilos %HILOS% || exit /b 1
)
