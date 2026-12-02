# Comprueba la salud de llama.cpp (chat y embeddings) y del AI-Service.
# Si alguno no responde en dos revisiones seguidas, reinicia todo sin recompilar.
# Pensado para ejecutarse periódicamente desde el Programador de tareas
# (ver install-ai-service-task.ps1).
$ErrorActionPreference = "Stop"
Set-Location $PSScriptRoot

$watchLog = Join-Path $PSScriptRoot "logs\watchdog.log"
$failureFile = Join-Path $PSScriptRoot ".ai-service-watch-failures"
New-Item -ItemType Directory -Path (Split-Path $watchLog) -Force | Out-Null

if (Test-Path (Join-Path $PSScriptRoot ".ai-service-stopped")) {
    exit 0
}

function Write-WatchLog {
    param([string]$Message)
    "$(Get-Date -Format 'yyyy-MM-dd HH:mm:ss') $Message" |
        Add-Content -Path $watchLog -Encoding UTF8
}

$chatPort = 9931
$embeddingPort = 9932
if (Test-Path ".env") {
    foreach ($line in Get-Content ".env") {
        if ($line -match '^\s*LLAMACPP_CHAT_BASE_URL\s*=.*:(\d+)') { $chatPort = [int]$matches[1] }
        if ($line -match '^\s*LLAMACPP_EMBEDDINGS_BASE_URL\s*=.*:(\d+)') { $embeddingPort = [int]$matches[1] }
    }
}

$endpoints = [ordered]@{
    "LlamaCppChat" = "http://127.0.0.1:${chatPort}/health"
    "LlamaCppEmbeddings" = "http://127.0.0.1:${embeddingPort}/health"
    "AI-Service" = "http://127.0.0.1:8000/health"
}

$down = @()
foreach ($entry in $endpoints.GetEnumerator()) {
    try {
        # Timeout amplio: llama.cpp responde lento mientras procesa un prompt grande.
        $response = Invoke-WebRequest -Uri $entry.Value -TimeoutSec 30 -UseBasicParsing
        if ($response.StatusCode -ge 500) {
            $down += $entry.Key
        }
    } catch {
        $down += $entry.Key
    }
}

if ($down.Count -eq 0) {
    if (Test-Path $failureFile) {
        Remove-Item $failureFile -Force
    }
    exit 0
}

$failures = 1
if (Test-Path $failureFile) {
    $failures = [int](Get-Content $failureFile -Raw) + 1
}
Set-Content -Path $failureFile -Value $failures
Write-WatchLog "Sin respuesta ($failures): $($down -join ', ')"
# Una caída parcial puede ser momentánea (prompt largo); si no responde nada, se reinicia ya.
if ($failures -lt 2 -and $down.Count -lt $endpoints.Count) {
    exit 0
}

Write-WatchLog "Reiniciando AI-Service y llama.cpp."
try {
    & (Join-Path $PSScriptRoot "start-ai-service.ps1") -SkipBuild *>> $watchLog
    Remove-Item $failureFile -Force -ErrorAction SilentlyContinue
    Write-WatchLog "Reinicio completado."
} catch {
    Write-WatchLog "Reinicio fallido: $($_.Exception.Message)"
    exit 1
}
