$ErrorActionPreference = "Stop"
Set-Location $PSScriptRoot

$pidFile = Join-Path $PSScriptRoot ".ai-service-pids.json"
if (-not (Test-Path $pidFile)) {
    Write-Host "No hay archivo PID; cerrando por puertos."
    $pids = $null
} else {
    $pids = Get-Content $pidFile | ConvertFrom-Json
}

if ($pids) {
    foreach ($processId in @($pids.ChatPid, $pids.EmbeddingPid, $pids.AiServicePid)) {
        if ($processId) {
            Stop-Process -Id $processId -Force -ErrorAction SilentlyContinue
        }
    }
}

foreach ($port in @(9931, 9932, 8000)) {
    $listeners = Get-NetTCPConnection -State Listen -LocalPort $port `
        -ErrorAction SilentlyContinue
    foreach ($listener in $listeners) {
        if ($listener.OwningProcess) {
            Stop-Process -Id $listener.OwningProcess `
                -Force -ErrorAction SilentlyContinue
        }
    }
}

if (Test-Path $pidFile) {
    Remove-Item $pidFile -Force
}
