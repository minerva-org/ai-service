param(
    # El watchdog reinicia con el JAR ya compilado.
    [switch]$SkipBuild
)

$ErrorActionPreference = "Stop"
Set-Location $PSScriptRoot

# Evita que el watchdog y un arranque manual se ejecuten a la vez. El candado
# caduca a los 15 minutos por si un arranque se interrumpió con Ctrl+C.
$startLock = Join-Path $PSScriptRoot ".ai-service-start.lock"
if (Test-Path $startLock) {
    $lockItem = Get-Item $startLock
    $lockPid = [int](Get-Content $startLock -Raw)
    if ($lockItem.LastWriteTime -gt (Get-Date).AddMinutes(-15) -and
            $lockPid -ne $PID -and
            (Get-Process -Id $lockPid -ErrorAction SilentlyContinue)) {
        throw "Ya hay un arranque de AI-Service en curso (PID $lockPid)."
    }
}
Set-Content -Path $startLock -Value $PID
trap {
    # trap aplica a todo el script: solo libera el candado si es de este proceso.
    if ((Test-Path $startLock) -and ((Get-Content $startLock -Raw).Trim() -eq "$PID")) {
        Remove-Item $startLock -Force -ErrorAction SilentlyContinue
    }
    break
}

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

# Start-Process deja el proceso dentro del job de la sesión SSH, y Windows lo
# destruye al cerrarla. Win32_Process.Create lo crea desde el servicio WMI, fuera
# de ese job, así que sobrevive al cierre de la sesión. WMI no redirige la salida:
# se hace con cmd /c.
function Start-DetachedProcess {
    param(
        [string]$FilePath,
        [string]$Arguments,
        [string]$OutLog,
        [string]$ErrLog
    )
    $commandLine = "cmd.exe /c `"`"$FilePath`" $Arguments > `"$OutLog`" 2> `"$ErrLog`"`""
    $startup = New-CimInstance -ClassName Win32_ProcessStartup -ClientOnly `
        -Property @{ ShowWindow = [uint16]0 }
    $result = Invoke-CimMethod -ClassName Win32_Process -MethodName Create `
        -Arguments @{
            CommandLine = $commandLine
            CurrentDirectory = $PSScriptRoot
            ProcessStartupInformation = $startup
        }
    if ($result.ReturnValue -ne 0) {
        throw "No se pudo iniciar $FilePath (WMI código $($result.ReturnValue))."
    }
    # El PID es el de cmd.exe; stop usa taskkill /T, que cierra también al hijo.
    return [pscustomobject]@{ Id = [int]$result.ProcessId }
}
$targetDirectory = Join-Path $PSScriptRoot "target"

$mavenCommand = Get-Command mvn -ErrorAction SilentlyContinue
if (-not $mavenCommand) {
    throw "Maven no está instalado o no está en PATH."
}

# Clean stop: libera los puertos y los JAR antes de reconstruir o arrancar.
Write-Host "[1/5] Deteniendo instancias anteriores..."
$env:MINERVA_AI_RESTARTING = "1"
& (Join-Path $PSScriptRoot "stop-ai-service.ps1")
Remove-Item Env:\MINERVA_AI_RESTARTING
Remove-Item (Join-Path $PSScriptRoot ".ai-service-stopped") -Force -ErrorAction SilentlyContinue

# Conserva los logs del proceso anterior: suelen explicar por qué se cayó.
$logsDirectory = Join-Path $PSScriptRoot "logs"
$previousLogs = @(Get-ChildItem $PSScriptRoot -File |
    Where-Object { $_.Name -like "*.log" -and $_.Length -gt 0 })
if ($previousLogs.Count -gt 0) {
    $archive = Join-Path $logsDirectory (Get-Date -Format "yyyyMMdd-HHmmss")
    New-Item -ItemType Directory -Path $archive -Force | Out-Null
    $previousLogs | Move-Item -Destination $archive -Force
    Get-ChildItem $logsDirectory -Directory |
        Where-Object { $_.Name -match '^\d{8}-\d{6}$' } |
        Sort-Object Name -Descending |
        Select-Object -Skip 20 |
        Remove-Item -Recurse -Force
}
New-Item -ItemType Directory -Path $logsDirectory -Force | Out-Null

if ($SkipBuild -and (Test-Path $targetDirectory)) {
    Write-Host "[2/5] Usando el JAR ya compilado (-SkipBuild)."
} else {
    # Clean build: sin JAR ni clases anteriores en target/.
    Write-Host "[2/5] Compilando AI-Service desde cero..."
    & $mavenCommand.Source -f (Join-Path $PSScriptRoot "pom.xml") -DskipTests clean package
    if ($LASTEXITCODE -ne 0) {
        throw "No se pudo compilar AI-Service."
    }
}

$jarFiles = @(Get-ChildItem $targetDirectory -Filter "*.jar" |
    Where-Object { $_.Name -notlike "*-plain.jar" -and $_.Name -notlike "*.original" })
if ($jarFiles.Count -ne 1) {
    throw "Se esperaba un único JAR en target/ y hay $($jarFiles.Count)."
}
$jar = $jarFiles[0]
Write-Host "JAR: $($jar.FullName) ($([math]::Round($jar.Length / 1MB, 1)) MB)"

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

Write-Host "[3/5] Iniciando llama.cpp (chat y embeddings)..."
$chat = Start-DetachedProcess -FilePath $llamaServer `
    -Arguments "--model `"$chatModel`" --host 127.0.0.1 --port $chatPort --jinja$chatGpuArgs" `
    -OutLog $chatOutLog `
    -ErrLog $chatErrLog

$embedding = Start-DetachedProcess -FilePath $llamaServer `
    -Arguments "--model `"$embeddingModel`" --host 127.0.0.1 --port $embeddingPort --embedding --pooling cls --batch-size 1024 --ubatch-size 1024$embeddingGpuArgs" `
    -OutLog $embeddingOutLog `
    -ErrLog $embeddingErrLog

# Se guardan los PID desde ya para que stop pueda limpiar aunque el arranque falle.
function Save-Pids {
    param($Ai)
    @{
        ChatPid = $chat.Id
        EmbeddingPid = $embedding.Id
        AiServicePid = if ($Ai) { $Ai.Id } else { $null }
    } | ConvertTo-Json | Set-Content (Join-Path $PSScriptRoot ".ai-service-pids.json")
}
Save-Pids -Ai $null

Wait-Endpoint `
    -Name "LlamaCppChat" `
    -Url "http://127.0.0.1:${chatPort}/health"
Wait-Endpoint `
    -Name "LlamaCppEmbeddings" `
    -Url "http://127.0.0.1:${embeddingPort}/health"

Write-Host "[4/5] Iniciando AI-Service..."
# Si la JVM se queda sin memoria, termina (para que el watchdog la reinicie)
# y deja el volcado y el informe de la caída en logs\.
$javaOptions = "-XX:+ExitOnOutOfMemoryError -XX:+HeapDumpOnOutOfMemoryError " +
    "-XX:HeapDumpPath=`"$logsDirectory`" -XX:ErrorFile=`"$logsDirectory\hs_err_pid%p.log`""
if ($envValues["AI_SERVICE_JAVA_OPTS"]) {
    $javaOptions = "$($envValues["AI_SERVICE_JAVA_OPTS"]) $javaOptions"
}
$javaCommand = Get-Command java -ErrorAction SilentlyContinue
if (-not $javaCommand) {
    throw "Java no está instalado o no está en PATH."
}
$ai = Start-DetachedProcess -FilePath $javaCommand.Source `
    -Arguments "$javaOptions -jar `"$($jar.FullName)`"" `
    -OutLog $aiOutLog `
    -ErrLog $aiErrLog
Save-Pids -Ai $ai

Write-Host "[5/5] Verificando salud..."
Wait-Endpoint `
    -Name "AI-Service" `
    -Url "http://127.0.0.1:8000/health"
Write-Host "[OK] AI-Service iniciado con $($jar.Name)."
Write-Host "Revisa ai-service.out.log (AI_SERVICE_JUDGE) para confirmar el juez activo."
Remove-Item $startLock -Force -ErrorAction SilentlyContinue
