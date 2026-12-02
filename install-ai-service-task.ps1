# Registra en el Programador de tareas el watchdog de AI-Service.
# Ejecutar una vez, en PowerShell como administrador:
#   .\install-ai-service-task.ps1             # instala
#   .\install-ai-service-task.ps1 -Uninstall  # elimina
# La tarea corre aunque nadie tenga sesión iniciada y no depende de SSH:
# los procesos iniciados desde una sesión SSH mueren al cerrarla.
param([switch]$Uninstall)

$ErrorActionPreference = "Stop"
$taskName = "Minerva AI-Service watchdog"

$isAdmin = ([Security.Principal.WindowsPrincipal] [Security.Principal.WindowsIdentity]::GetCurrent()).
    IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)
if (-not $isAdmin) {
    throw "Ejecuta este script en PowerShell como administrador."
}

if ($Uninstall) {
    Unregister-ScheduledTask -TaskName $taskName -Confirm:$false -ErrorAction SilentlyContinue
    Write-Host "[OK] Tarea '$taskName' eliminada."
    return
}

$watchScript = Join-Path $PSScriptRoot "watch-ai-service.ps1"
$action = New-ScheduledTaskAction `
    -Execute "powershell.exe" `
    -Argument "-NoProfile -ExecutionPolicy Bypass -WindowStyle Hidden -File `"$watchScript`"" `
    -WorkingDirectory $PSScriptRoot

$atStartup = New-ScheduledTaskTrigger -AtStartup
$everyTwoMinutes = New-ScheduledTaskTrigger -Once -At (Get-Date) `
    -RepetitionInterval (New-TimeSpan -Minutes 2)

# S4U: corre con el usuario actual sin guardar su contraseña ni requerir sesión abierta.
$principal = New-ScheduledTaskPrincipal `
    -UserId "$env:USERDOMAIN\$env:USERNAME" `
    -LogonType S4U `
    -RunLevel Highest

$settings = New-ScheduledTaskSettingsSet `
    -MultipleInstances IgnoreNew `
    -ExecutionTimeLimit (New-TimeSpan -Minutes 20) `
    -AllowStartIfOnBatteries `
    -DontStopIfGoingOnBatteries `
    -StartWhenAvailable

Register-ScheduledTask `
    -TaskName $taskName `
    -Action $action `
    -Trigger @($atStartup, $everyTwoMinutes) `
    -Principal $principal `
    -Settings $settings `
    -Force | Out-Null

Write-Host "[OK] Tarea '$taskName' registrada (al iniciar Windows y cada 2 minutos)."
Write-Host "Historial: logs\watchdog.log"
