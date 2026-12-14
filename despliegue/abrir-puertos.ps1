# Abre en el firewall de Windows los puertos TCP del sistema, para cualquier programa:
#   7001-7208  MainServer (clientes 7001-7008, consenso 7101-7108, archivos 7201-7208)
#   7601-7603  AIController (MainServer, workers, otro controller)
#   7900       agente de despliegue (consola)
#   8080       pasarela web
#   8081       camara-web-cpp
# (arquitectura.md 10; los puertos son un borrador). El firewall pide permiso por programa (aceptar java.exe no habilita
# aicontroller.exe ni aiworker.exe); esta regla de entrada por puertos sirve para todos. Se corre UNA VEZ por laptop,
# en PowerShell como administrador, desde la raiz del repo:
#
#   powershell -ExecutionPolicy Bypass -File despliegue\abrir-puertos.ps1
#
# Para quitarla: despliegue\abrir-puertos.ps1 -Quitar

param([switch]$Quitar)

$puertos = @("7001-7208", "7601-7603", "7900", "8080-8081")
$nombre = "CC4P1 reconocimiento de rostros (TCP " + ($puertos -join ", ") + ")"

$esAdmin = ([Security.Principal.WindowsPrincipal][Security.Principal.WindowsIdentity]::GetCurrent()
    ).IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)
if (-not $esAdmin) {
    Write-Error "Hace falta PowerShell como administrador (clic derecho, Ejecutar como administrador)."
    exit 1
}

# Quita tambien la regla de una version anterior de la lista de puertos.
Get-NetFirewallRule -ErrorAction SilentlyContinue | Where-Object { $_.DisplayName -like "CC4P1 reconocimiento de rostros*" } |
    Remove-NetFirewallRule
if ($Quitar) {
    Write-Host "Regla quitada: $nombre"
    exit 0
}

New-NetFirewallRule -DisplayName $nombre -Direction Inbound -Protocol TCP -LocalPort $puertos `
    -Action Allow -Profile Any | Out-Null
Write-Host "Regla creada: $nombre (entrada, todos los perfiles de red)"
