$ErrorActionPreference = "Stop"
Set-Location $PSScriptRoot

if (-not (Test-Path ".env")) {
    Copy-Item ".env.example" ".env"
}

function Read-DotEnv {
    param([string]$Path)
    $values = @{}
    foreach ($line in Get-Content $Path) {
        $trimmed = $line.Trim()
        if (-not $trimmed -or $trimmed.StartsWith("#")) {
            continue
        }
        $separator = $trimmed.IndexOf("=")
        if ($separator -gt 0) {
            $name = $trimmed.Substring(0, $separator).Trim()
            $value = $trimmed.Substring($separator + 1).Trim().Trim('"')
            $values[$name] = $value
        }
    }
    return $values
}

$envValues = Read-DotEnv ".env"
foreach ($entry in $envValues.GetEnumerator()) {
    [Environment]::SetEnvironmentVariable(
        $entry.Key,
        $entry.Value,
        "Process")
}

$llamaServer = $envValues["LLAMA_SERVER_BINARY"]
$chatModel = $envValues["LLAMA_CHAT_MODEL"]
$embeddingModel = $envValues["LLAMA_EMBEDDINGS_MODEL"]
$chatPort = "9931"
$embeddingPort = "9932"
$llamaDevice = $envValues["LLAMA_DEVICE"]
$llamaChatGpuLayers = $envValues["LLAMA_N_GPU_LAYERS"]
$llamaEmbeddingGpuLayers = $envValues["LLAMA_EMBEDDINGS_N_GPU_LAYERS"]
$llamaMainGpu = $envValues["LLAMA_MAIN_GPU"]

if (-not $llamaChatGpuLayers) {
    $llamaChatGpuLayers = "99"
}
if (-not $llamaEmbeddingGpuLayers) {
    $llamaEmbeddingGpuLayers = "99"
}

$chatGpuArgs = ""
$embeddingGpuArgs = ""
if ($llamaDevice) {
    $chatGpuArgs += " --device `"$llamaDevice`""
    $embeddingGpuArgs += " --device `"$llamaDevice`""
}
if ($llamaChatGpuLayers -match '^\d+$') {
    $chatGpuArgs += " --n-gpu-layers $llamaChatGpuLayers"
} elseif ($llamaChatGpuLayers) {
    throw "LLAMA_N_GPU_LAYERS debe ser un numero entero."
}
if ($llamaEmbeddingGpuLayers -match '^\d+$') {
    $embeddingGpuArgs += " --n-gpu-layers $llamaEmbeddingGpuLayers"
} elseif ($llamaEmbeddingGpuLayers) {
    throw "LLAMA_EMBEDDINGS_N_GPU_LAYERS debe ser un numero entero."
}
if ($llamaMainGpu -match '^\d+$') {
    $chatGpuArgs += " --main-gpu $llamaMainGpu"
    $embeddingGpuArgs += " --main-gpu $llamaMainGpu"
} elseif ($llamaMainGpu) {
    throw "LLAMA_MAIN_GPU debe ser un numero entero."
}

# Contexto total del chat; se reparte entre los slots paralelos.
foreach ($option in @(
    @{ Name = "LLAMA_CHAT_CTX_SIZE"; Flag = "--ctx-size" },
    @{ Name = "LLAMA_CHAT_PARALLEL"; Flag = "--parallel" })) {
    $value = $envValues[$option.Name]
    if ($value -match '^[1-9]\d*$') {
        $chatGpuArgs += " $($option.Flag) $value"
    } elseif ($value) {
        throw "$($option.Name) debe ser un entero positivo."
    }
}

foreach ($required in @(
    @{ Name = "LLAMA_SERVER_BINARY"; Value = $llamaServer },
    @{ Name = "LLAMA_CHAT_MODEL"; Value = $chatModel },
    @{ Name = "LLAMA_EMBEDDINGS_MODEL"; Value = $embeddingModel })) {
    if (-not $required.Value -or $required.Value.Contains("C:\Ruta\")) {
        throw "Configura $($required.Name) en .env."
    }
}

if (-not (Test-Path $llamaServer)) {
    throw "No existe LLAMA_SERVER_BINARY: $llamaServer"
}
if (-not (Test-Path $chatModel)) {
    throw "No existe LLAMA_CHAT_MODEL: $chatModel"
}
if (-not (Test-Path $embeddingModel)) {
    throw "No existe LLAMA_EMBEDDINGS_MODEL: $embeddingModel"
}

$chatOutLog = Join-Path $PSScriptRoot "llama-chat.out.log"
$chatErrLog = Join-Path $PSScriptRoot "llama-chat.err.log"
$embeddingOutLog = Join-Path $PSScriptRoot "llama-embeddings.out.log"
$embeddingErrLog = Join-Path $PSScriptRoot "llama-embeddings.err.log"
$aiOutLog = Join-Path $PSScriptRoot "ai-service.out.log"
$aiErrLog = Join-Path $PSScriptRoot "ai-service.err.log"

function Test-TcpPort {
    param([int]$Port)
    $connection = Get-NetTCPConnection -State Listen `
        -LocalPort $Port -ErrorAction SilentlyContinue
    return $null -ne $connection
}

$chat = $null
if (-not (Test-TcpPort $chatPort)) {
    $chat = Start-Process -FilePath $llamaServer `
        -ArgumentList "--model `"$chatModel`" --host 127.0.0.1 --port $chatPort --jinja$chatGpuArgs" `
        -WorkingDirectory $PSScriptRoot `
        -RedirectStandardOutput $chatOutLog `
        -RedirectStandardError $chatErrLog `
        -WindowStyle Hidden `
        -PassThru
}

$embedding = $null
if (-not (Test-TcpPort $embeddingPort)) {
    $embedding = Start-Process -FilePath $llamaServer `
        -ArgumentList "--model `"$embeddingModel`" --host 127.0.0.1 --port $embeddingPort --embedding --pooling cls --batch-size 1024 --ubatch-size 1024$embeddingGpuArgs" `
        -WorkingDirectory $PSScriptRoot `
        -RedirectStandardOutput $embeddingOutLog `
        -RedirectStandardError $embeddingErrLog `
        -WindowStyle Hidden `
        -PassThru
}

function Wait-Endpoint {
    param(
        [string]$Name,
        [string]$Url,
        [int]$Attempts = 120
    )
    for ($attempt = 0; $attempt -lt $Attempts; $attempt++) {
        try {
            $response = Invoke-WebRequest -Uri $Url -TimeoutSec 5 -UseBasicParsing
            if (($response.StatusCode -ge 200) -and ($response.StatusCode -lt 500)) {
                Write-Host "[OK] ${Name}: $Url"
                return
            }
        } catch {
            Start-Sleep -Seconds 2
        }
    }
    throw "$Name no respondió: $Url"
}

Wait-Endpoint `
    -Name "LlamaCppChat" `
    -Url "http://127.0.0.1:${chatPort}/health"
Wait-Endpoint `
    -Name "LlamaCppEmbeddings" `
    -Url "http://127.0.0.1:${embeddingPort}/health"

$mavenCommand = Get-Command mvn -ErrorAction SilentlyContinue
if (-not $mavenCommand) {
    throw "Maven no está instalado o no está en PATH."
}

& $mavenCommand.Source -f (Join-Path $PSScriptRoot "pom.xml") -DskipTests package
if ($LASTEXITCODE -ne 0) {
    throw "No se pudo compilar AI-Service."
}

$jarFiles = Get-ChildItem (Join-Path $PSScriptRoot "target") -Filter "*.jar" |
    Where-Object { $_.Name -notlike "*-plain.jar" }
if ($jarFiles.Count -eq 0) {
    throw "No se generó el JAR de AI-Service."
}
$jar = $jarFiles | Sort-Object LastWriteTime -Descending | Select-Object -First 1

$ai = $null
if (-not (Test-TcpPort 8000)) {
    $ai = Start-Process -FilePath "java" `
        -ArgumentList "-jar `"$($jar.FullName)`"" `
        -WorkingDirectory $PSScriptRoot `
        -RedirectStandardOutput $aiOutLog `
        -RedirectStandardError $aiErrLog `
        -WindowStyle Hidden `
        -PassThru
}

@{
    ChatPid = if ($chat) { $chat.Id } else { $null }
    EmbeddingPid = if ($embedding) { $embedding.Id } else { $null }
    AiServicePid = if ($ai) { $ai.Id } else { $null }
} | ConvertTo-Json | Set-Content (Join-Path $PSScriptRoot ".ai-service-pids.json")

$targets = @{
    "AI-Service" = "http://127.0.0.1:8000/health"
}

foreach ($entry in $targets.GetEnumerator()) {
    $ready = $false
    for ($attempt = 0; $attempt -lt 120; $attempt++) {
        try {
            $response = Invoke-WebRequest -Uri $entry.Value -TimeoutSec 5 -UseBasicParsing
            if ($response.StatusCode -ge 200 -and $response.StatusCode -lt 500) {
                $ready = $true
                break
            }
        } catch {
            Start-Sleep -Seconds 2
        }
    }
    if (-not $ready) {
        throw "$($entry.Key) no respondió: $($entry.Value)"
    }
    Write-Host "[OK] $($entry.Key): $($entry.Value)"
}
