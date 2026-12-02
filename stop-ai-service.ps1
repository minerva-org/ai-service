$ErrorActionPreference = "Stop"
Set-Location $PSScriptRoot

$pidFile = Join-Path $PSScriptRoot ".ai-service-pids.json"
$ports = @(9931, 9932, 8000)
$jarDirectory = Join-Path $PSScriptRoot "target"

function Stop-ProcessTree {
    param([int]$ProcessId, [string]$Reason)
    $process = Get-Process -Id $ProcessId -ErrorAction SilentlyContinue
    if (-not $process) {
        return
    }
    Write-Host "[STOP] $($process.ProcessName) (PID $ProcessId) - $Reason"
    & taskkill.exe /PID $ProcessId /T /F 2>&1 | Out-Null
}

function Get-ListeningPids {
    param([int[]]$Ports)
    Get-NetTCPConnection -State Listen -LocalPort $Ports `
        -ErrorAction SilentlyContinue |
        Select-Object -ExpandProperty OwningProcess -Unique |
        Where-Object { $_ -gt 0 }
}

# 1. PIDs registrados por start-ai-service.ps1.
if (Test-Path $pidFile) {
    $saved = Get-Content $pidFile -Raw | ConvertFrom-Json
    foreach ($processId in @($saved.ChatPid, $saved.EmbeddingPid, $saved.AiServicePid)) {
        if ($processId) {
            Stop-ProcessTree -ProcessId $processId -Reason "PID registrado"
        }
    }
} else {
    Write-Host "No hay archivo de PID; se cierra por puertos y por JAR."
}

# 2. Cualquier proceso que siga escuchando en los puertos del servicio.
foreach ($processId in (Get-ListeningPids -Ports $ports)) {
    Stop-ProcessTree -ProcessId $processId -Reason "escucha en un puerto de AI-Service"
}

# 3. Java que mantenga abierto un JAR de este proyecto (aunque ya no escuche).
$jarPrefix = $jarDirectory.ToLowerInvariant()
Get-CimInstance Win32_Process -Filter "Name = 'java.exe'" |
    Where-Object { $_.CommandLine -and $_.CommandLine.ToLowerInvariant().Contains($jarPrefix) } |
    ForEach-Object { Stop-ProcessTree -ProcessId $_.ProcessId -Reason "usa un JAR de AI-Service" }

# 4. Espera a que los puertos queden libres antes de devolver el control.
$deadline = (Get-Date).AddSeconds(30)
while ((Get-Date) -lt $deadline) {
    if (-not (Get-ListeningPids -Ports $ports)) {
        break
    }
    Start-Sleep -Milliseconds 500
}
$stillBusy = @(Get-ListeningPids -Ports $ports)
if ($stillBusy.Count -gt 0) {
    throw "No se pudieron liberar los puertos $($ports -join ', '). PID: $($stillBusy -join ', ')."
}

if (Test-Path $pidFile) {
    Remove-Item $pidFile -Force
}
# El watchdog no reinicia un servicio detenido a propósito (start borra la marca).
if (-not $env:MINERVA_AI_RESTARTING) {
    Set-Content -Path (Join-Path $PSScriptRoot ".ai-service-stopped") -Value (Get-Date -Format o)
}
Write-Host "[OK] AI-Service detenido y puertos liberados."
