# Minerva AI-Service

Servicio privado de IA construido con Spring Boot. Atiende operaciones de
Minerva API sin exponer PostgreSQL, MinIO ni credenciales internas.

La integración actual combina proveedores locales y, opcionalmente, Claude:

- `llama.cpp Chat`: extracción de la jerarquía curricular y, por defecto, juez de los conceptos.
- `llama.cpp Embeddings`: convierte fragmentos y nombres curriculares en vectores.
- `Claude`: puede actuar como juez de conceptos (`AI_JUDGE_PROVIDER=claude`).
- `Ollama`: proveedor alternativo conservado en el código.

Dos flujos están integrados:

1. **Materia:** extrae la jerarquía unidad-tema-concepto desde un plan de estudios.
2. **Grupo:** alimenta los conceptos del currículo de un grupo con definiciones
   (o información relevante) tomadas únicamente de las fuentes del grupo.

## Instalación completa en Windows

### Requisitos

- Windows x64.
- Java 25 o compatible con el proyecto.
- Maven 3.9 o posterior disponible en `PATH`.
- NVIDIA y un controlador actualizado si se usará CUDA.
- Espacio para los modelos GGUF y los ejecutables llama.cpp.

Comprueba Java y Maven:

```powershell
java -version
mvn -version
```

### 1. Instalar llama.cpp

Descarga el paquete oficial desde los releases de llama.cpp:

- https://github.com/ggml-org/llama.cpp/releases

Para NVIDIA RTX, descarga el paquete:

```text
Windows x64 (CUDA 12)
llama-b<build>-bin-win-cuda-12.4-x64.zip
```

Descarga también el paquete complementario de DLL:

```text
cudart-llama-bin-win-cuda-12.4-x64.zip
```

Para una computadora sin CUDA disponible, se puede descargar:

```text
Windows x64 (CPU)
llama-b<build>-bin-win-cpu-x64.zip
```

Extrae ambos archivos CUDA en la misma carpeta, por ejemplo:

```text
C:\Tools\llama-cpp-cuda\
```

Después localiza:

```text
C:\Tools\llama-cpp-cuda\llama-server.exe
```

El archivo `llama-server.exe` debe quedar junto a:

```text
ggml-cuda.dll
cudart64_12.dll
cublas64_12.dll
cublasLt64_12.dll
```

Para el paquete CPU sin GPU, el ejecutable puede estar en:

```text
C:\Tools\llama-cpp-cpu\llama-server.exe
```

Puedes localizarlo con PowerShell:

```powershell
Get-ChildItem C:\Tools -Filter llama-server.exe -Recurse
```

Verifica el ejecutable:

```powershell
& "C:\Tools\llama-cpp-cuda\llama-server.exe" --version
& "C:\Tools\llama-cpp-cuda\llama-server.exe" --help
```

### 2. Instalar los modelos GGUF

Chat recomendado:

```text
ggml-org/gemma-4-E2B-it-GGUF
```

Cuantización utilizada actualmente:

```text
gemma-4-E2B-it-Q8_0.gguf
```

Embeddings recomendado:

```text
ggml-org/embeddinggemma-300M-GGUF
```

Cuantización utilizada actualmente:

```text
embeddinggemma-300M-Q8_0.gguf
```

Puedes descargar manualmente los `.gguf` desde Hugging Face o usar la caché
de herramientas compatibles. Con el instalador actual, AI-Service necesita
rutas locales completas de ambos archivos.

Ejemplo de rutas reales:

```text
C:\Users\Usuario\.cache\huggingface\hub\models--ggml-org--gemma-4-E2B-it-GGUF\snapshots\<snapshot>\gemma-4-E2B-it-Q8_0.gguf
```

```text
C:\Users\Usuario\.cache\huggingface\hub\models--ggml-org--embeddinggemma-300M-GGUF\snapshots\<snapshot>\embeddinggemma-300M-Q8_0.gguf
```

Puedes localizar todos los modelos con:

```powershell
Get-ChildItem "$env:USERPROFILE\.cache\huggingface\hub" `
  -Filter *.gguf -Recurse
```

### 3. Descargar los modelos

Instala Hugging Face CLI si aun no existe:

```powershell
python -m pip install --upgrade huggingface_hub
huggingface-cli login
```

Descarga el modelo de chat:

```powershell
huggingface-cli download `
  ggml-org/gemma-4-E2B-it-GGUF `
  gemma-4-E2B-it-Q8_0.gguf `
  --local-dir C:\Tools\models
```

Descarga el modelo de embeddings:

```powershell
huggingface-cli download `
  ggml-org/embeddinggemma-300M-GGUF `
  embeddinggemma-300M-Q8_0.gguf `
  --local-dir C:\Tools\models
```

Resultado esperado:

```text
C:\Tools\models\gemma-4-E2B-it-Q8_0.gguf
C:\Tools\models\embeddinggemma-300M-Q8_0.gguf
```

### 4. Inicializar llama-server

Chat con CUDA:

```powershell
& "C:\Tools\llama-cpp-cuda\llama-server.exe" `
  --model "C:\Tools\models\gemma-4-E2B-it-Q8_0.gguf" `
  --host 127.0.0.1 `
  --port 9931 `
  --device CUDA0 `
  --n-gpu-layers 99 `
  --main-gpu 0 `
  --jinja
```

Embeddings con CUDA:

```powershell
& "C:\Tools\llama-cpp-cuda\llama-server.exe" `
  --model "C:\Tools\models\embeddinggemma-300M-Q8_0.gguf" `
  --host 127.0.0.1 `
  --port 9932 `
  --device CUDA0 `
  --n-gpu-layers 99 `
  --main-gpu 0 `
  --embedding `
  --pooling cls
```

Chat sin CUDA:

```powershell
& "C:\Tools\llama-cpp-cuda\llama-server.exe" `
  --model "C:\Tools\models\gemma-4-E2B-it-Q8_0.gguf" `
  --host 127.0.0.1 `
  --port 9931 `
  --jinja
```

Embeddings sin CUDA:

```powershell
& "C:\Tools\llama-cpp-cuda\llama-server.exe" `
  --model "C:\Tools\models\embeddinggemma-300M-Q8_0.gguf" `
  --host 127.0.0.1 `
  --port 9932 `
  --embedding `
  --pooling cls
```

Verifica los servidores:

```powershell
Invoke-RestMethod http://127.0.0.1:9931/v1/models
Invoke-RestMethod http://127.0.0.1:9932/v1/models
```

## Estado actual

### Flujo de materia

```text
Documento de plan de estudio
  -> validación de formato y contenido real
  -> extraccion estructurada PDF/DOCX/PPTX/XLSX/texto
  -> Markdown con paginas, hojas, diapositivas y tablas
  -> chunking con intersección
  -> llamadas de chat por fragmento
  -> unión y validación unidad-tema-concepto
  -> embedding de unidades, temas y conceptos
  -> persistencia en PostgreSQL/pgvector
```

El resultado se muestra al usuario como propuesta editable antes de persistirlo.
La persistencia de embeddings se realiza para el plan curricular de la materia.

### Flujo de grupo (alimentación de conceptos)

```text
Fuentes del grupo (PDF)
  -> chunks de 1000 caracteres con 100 de solapamiento + embeddings
  -> embeddings de los conceptos del grupo
  -> por concepto: búsqueda léxica exacta y, si no hay definición, vecinos vectoriales
  -> hasta 5 candidatos con el fragmento anterior y el posterior
  -> juez (Claude o llama.cpp) elige la definición y cita el texto literal
  -> la cita se verifica contra la fuente antes de agregarse al concepto
```

Cada concepto recibe como máximo una descripción, siempre extraída de las
fuentes. El resultado se muestra como propuesta que el usuario revisa y guarda.

## Arquitectura

```mermaid
flowchart LR
    Browser[Frontend] --> API[Minerva Spring Boot API]
    API -->|X-AI-Service-Key| AI[Minerva AI-Service]
    AI --> Chat[llama.cpp Chat :9931]
    AI --> Embed[llama.cpp Embeddings :9932]
    AI -.->|juez opcional| Claude[Claude API]
    API --> DB[(PostgreSQL + pgvector)]
    API --> S3[(MinIO/S3)]

    Chat --> AI
    Embed --> AI
```

### Responsabilidades

| Componente | Responsabilidad |
|---|---|
| Frontend | Iniciar tareas, mostrar progreso y permitir revisión |
| Minerva API | Autorización, almacenamiento, persistencia, tareas y recuperación de candidatos (léxica y vectorial) |
| AI-Service | Extracción, chunking, embeddings, juicio por concepto y validación |
| llama.cpp Chat | Generar jerarquía curricular JSON; juez local de conceptos |
| llama.cpp Embeddings | Vectorizar nodos, fragmentos de fuentes y conceptos |
| Claude | Juez opcional de conceptos |
| PostgreSQL/pgvector | Conservar nodos, fragmentos y vectores `768` |
| MinIO/S3 | Conservar documentos originales |

## Documentos soportados

AI-Service acepta:

- PDF
- DOCX
- PPTX
- XLSX
- TXT
- MD
- JSON
- CSV
- LOG

La validación combina:

- extension declarada;
- MIME declarado;
- firma real del archivo;
- metadatos OOXML;
- checksum SHA-256 en el backend.

La extension no puede ocultar otro tipo de contenido: por ejemplo, un archivo
renombrado a `.pdf` sin firma `%PDF-` sera rechazado.

No hay OCR. Un PDF escaneado sin texto seleccionable se considera sin contenido
extraible.

## Flujo curricular de materia

```mermaid
sequenceDiagram
    actor Usuario
    participant Frontend
    participant API as Minerva API
    participant AI as AI-Service
    participant Chat as llama.cpp Chat
    participant Embed as llama.cpp Embeddings
    participant DB as PostgreSQL pgvector

    Usuario->>Frontend: Seleccionar plan de estudio
    Frontend->>API: POST multipart /materias/extract/tareas
    API->>AI: Crear tarea documental
    AI-->>API: tareaId
    API-->>Frontend: tareaId
    Frontend->>API: Polling GET /materias/extract/tareas/{tareaId}
    API->>AI: Consultar progreso
    AI->>AI: Extraer texto estructurado
    AI->>AI: Dividir en chunks de 1500 caracteres
    AI->>Chat: Analizar fragmentos uno por uno
    Chat-->>AI: unidad/tema/concepto JSON
    AI->>AI: Fusionar, deduplicar y validar
    AI-->>API: resultado completo
    API-->>Frontend: COMPLETADA + JSON
    Usuario->>Frontend: Revisar y guardar materia
    Frontend->>API: Guardar materia confirmada
    API->>Embed: Generar embeddings de unidades, temas y conceptos
    Embed-->>API: vectores de 768 dimensiones
    API->>DB: Guardar curriculum y conocimiento_materia
```

El usuario puede modificar el JSON temporal antes de persistir. AI-Service no
puede convertir placeholders como `el primero` o `el segundo` en nodos
académicos, y no genera unidades o conceptos fuera del documento recibido.

### Chunking

| Uso | Tamaño | Solapamiento |
|---|---|---|
| Extracción de materia (chat) | 1500 caracteres | 150 |
| Fuentes del grupo (RAG) | 1000 caracteres | 100 |

El solapamiento conserva contexto entre fragmentos consecutivos y evita que
una unidad, tema, concepto o definición quede cortado entre dos fragmentos.

## Alimentación de conceptos del grupo

```mermaid
sequenceDiagram
    actor Usuario
    participant Frontend
    participant API as Minerva API
    participant AI as AI-Service
    participant Juez as Juez (Claude o llama.cpp)
    participant DB as PostgreSQL pgvector

    Usuario->>Frontend: Generar contenido desde las fuentes
    Frontend->>API: POST /api/grupos/{id}/curriculo/generar (árbol del editor)
    API->>AI: Embeddings de conceptos nuevos del árbol
    API->>DB: Búsqueda léxica sobre todos los fragmentos del grupo
    API->>DB: Vecinos vectoriales si no hay definición léxica
    API->>AI: Tarea CURRICULUM_GENERATE con candidatos por concepto
    loop Por concepto (concurrencia limitada)
        AI->>Juez: Concepto + hasta 5 candidatos con contexto
        Juez-->>AI: tipo, candidato y texto literal
        AI->>AI: Verificar la cita contra la fuente
    end
    AI-->>API: Árbol con contenido propuesto
    API-->>Frontend: COMPLETADA
```

### Recuperación de candidatos (Minerva API)

1. **Léxica:** busca el nombre del concepto (sin acentos ni mayúsculas, como
   palabra completa) en todos los fragmentos del grupo. Los fragmentos con
   forma de definición (`X es…`, `X se define como…`, `se denomina X`) van
   primero y en orden de documento.
2. **Vectorial:** si no hay definición léxica, agrega vecinos por distancia
   coseno (umbral `0.55`) con el embedding del concepto del grupo.
3. A cada candidato se le añade el fragmento anterior y el posterior.

Los embeddings de conceptos del grupo se guardan en
`conocimiento_curriculo_grupo`, identificados por el hash del texto del
concepto (`Unidad: … / Tema: … / Concepto: …`); así funcionan con conceptos
sin guardar o renombrados.

### Juicio por concepto (AI-Service)

El juez recibe el concepto y hasta 5 candidatos y responde con un JSON:

```json
{ "tipo": "definicion", "candidato": 2, "texto": "Scrum es un marco de trabajo…" }
```

- `tipo`: `definicion`, `informacion_relevante` o `ninguna`.
- `texto` debe aparecer **literalmente** en el candidato citado (se ignoran
  mayúsculas, acentos y puntuación). Si no, se reintenta una vez con la
  corrección y luego se descarta.
- Se rechazan preguntas, instrucciones y textos de más de 600 caracteres.
- Solo se usa lo que está en las fuentes, nunca conocimiento del modelo.
- **Conceptos que ya tienen contenido siguen evaluándose.** El juez recibe hasta
  3 contenidos existentes (marcados "no lo repitas") y solo debe elegir
  información relevante que aporte algo distinto; si repite o parafrasea lo que
  ya hay se pide corregir, y si no hay nada nuevo responde `ninguna`. El
  contenido nuevo se agrega al existente, nunca lo reemplaza.

### Errores y resultados parciales

- Fallos temporales del proveedor (timeout, 429, 5xx) se reintentan con espera.
- Si un concepto falla, los demás continúan; el resultado incluye
  `CONCEPTOS_NO_REVISADOS`. Si fallan todos, la tarea termina en `ERROR`.
- Sin contenido útil: `SIN_INFORMACION_RELEVANTE`.
- Al usuario solo llegan mensajes comprensibles; el detalle técnico queda en
  los logs.

### Logs para depuración

| Evento | Contenido |
|---|---|
| `TAREA_CURRICULO_INICIO` | tarea, grupo y cantidad de candidatos |
| `CORRELACIONES_ENTRANTES` | conceptos, candidatos y concurrencia |
| `CONCEPTO_REVISION` | posición `n/total`, concepto y candidatos |
| `JUICIO_EVIDENCIA` | proveedor, modelo, origen y fragmento de cada candidato |
| `JUICIO_JSON` | respuesta del modelo (truncada) por intento |
| `JUICIO_RESULTADO` | tipo, documento, fragmento y duración |
| `JUICIO_CORRECCION` / `JUICIO_DESCARTADO` | por qué se pidió corrección o se descartó |
| `MODELO_REINTENTO` | reintentos por fallos temporales |
| `CONCEPTO_FALLIDO` / `TAREA_ERROR` | detalle técnico y traza |
| `TAREA_CANCELADA` / `TAREA_DETENIDA` | se pidió cancelar / el hilo de la tarea ya se detuvo |
| `ALIMENTACION_CONCEPTOS` | totales: revisados, relevantes, fallidos y contenidos |

## Embeddings

Se usa un modelo de embeddings independiente del chat.

| Tabla | Contenido |
|---|---|
| `conocimiento_materia` | Nodos del plan de la materia (unidad, tema, concepto) |
| `conocimiento_grupo` | Fragmentos de las fuentes de cada grupo |
| `conocimiento_curriculo_grupo` | Conceptos del currículo de cada grupo |

Todas conservan el embedding `VECTOR(768)` y el modelo utilizado.
`conocimiento_materia` además guarda materia, documento, tipo e ID de nodo, ruta
semántica y texto representativo.

Ejemplo de ruta:

```text
Unidad: Servicios de Red
/ Tema: Servicios de Internet
/ Concepto: DNS
```

Los embeddings se generan por lotes de hasta 32 textos. Las fuentes se
deduplican por checksum SHA-256, por lo que un mismo PDF no se procesa dos
veces.

## Providers

`AI_PROVIDER` selecciona el proveedor general (chat y embeddings):

```properties
AI_PROVIDER=llama-cpp
AI_PROVIDER=ollama
AI_PROVIDER=claude
```

El chat y el juez de conceptos pueden asignarse por separado, por ejemplo
llama.cpp para chat y embeddings y Claude solo como juez:

```properties
AI_CHAT_PROVIDER=llama-cpp
AI_JUDGE_PROVIDER=claude
ANTHROPIC_API_KEY=
ANTHROPIC_MODEL=claude-sonnet-4-6
AI_JUDGE_CONCURRENCY=0
```

Para usar el modelo local como juez, `AI_JUDGE_PROVIDER=llama-cpp`. Si no se
define, el juez usa el mismo proveedor que el chat.

- Al arrancar se registra `AI_SERVICE_JUDGE: proveedor=..., modelo=...`.
- Si `AI_JUDGE_PROVIDER` apunta a un proveedor que no está cargado, el servicio
  no arranca y lo indica, en vez de usar otro modelo en silencio.
- `AI_JUDGE_CONCURRENCY` es un tope de revisiones de conceptos en paralelo.
  Con `0` (por defecto) es automático: con llama.cpp se usan todos los slots
  del servidor (`--parallel`, que el AI-Service consulta en `/props`) y con
  otros proveedores 4. Un valor positivo limita ese número.
- `ANTHROPIC_API_KEY` es secreta: va solo en `.env`, que no se versiona.

Llama.cpp es el modo recomendado para servidor local.

### llama.cpp chat

```text
LLAMACPP_CHAT_BASE_URL=http://127.0.0.1:9931/v1
LLAMACPP_CHAT_MODEL=gemma-chat
```

### llama.cpp embeddings

```text
LLAMACPP_EMBEDDINGS_BASE_URL=http://127.0.0.1:9932/v1
LLAMACPP_EMBEDDINGS_MODEL=embeddinggemma
```

Ambos servidores deben estar activos al iniciar AI-Service.

## GPU NVIDIA

El script puede lanzar un build CUDA existente.

Para Windows x64, obtén el paquete oficial:

- llama.cpp Windows x64 CUDA
- paquete de DLL CUDA correspondiente

Los DLL deben permanecer junto a `llama-server.exe`.

Ejemplo `.env`:

```properties
AI_PROVIDER=llama-cpp
LLAMA_SERVER_BINARY=C:\Tools\llama-cpp-cuda\llama-server.exe
LLAMA_CHAT_MODEL=C:\Ruta\models\gemma-chat.gguf
LLAMA_EMBEDDINGS_MODEL=C:\Ruta\models\embeddinggemma.gguf

LLAMA_DEVICE=CUDA0
LLAMA_N_GPU_LAYERS=99
LLAMA_EMBEDDINGS_N_GPU_LAYERS=99
LLAMA_MAIN_GPU=0
LLAMACPP_CHAT_BASE_URL=http://127.0.0.1:9931/v1
LLAMACPP_EMBEDDINGS_BASE_URL=http://127.0.0.1:9932/v1
LLAMACPP_CHAT_MODEL=gemma-chat
LLAMACPP_EMBEDDINGS_MODEL=embeddinggemma
LLAMACPP_TIMEOUT=900s
AI_SERVICE_API_KEY=<clave-interna-de-al-menos-32-caracteres>
AI_SERVICE_PORT=8000
```

Verifica dispositivos con:

```powershell
& "C:\Tools\llama-cpp-cuda\llama-server.exe" --list-devices
```

Debe aparecer NVIDIA, por ejemplo:

```text
CUDA0: NVIDIA GeForce RTX 2070
```

Sin CUDA visible, no se debe configurar `LLAMA_DEVICE=CUDA0`.

### Contexto y paralelismo del chat

Si el juez falla con errores de contexto (el prompt excede el contexto
disponible), define estos valores en `.env`; el script los pasa a `llama-server`
como `--ctx-size` y `--parallel`:

```properties
LLAMA_CHAT_CTX_SIZE=16384
LLAMA_CHAT_PARALLEL=2
```

`LLAMA_CHAT_CTX_SIZE` es el contexto **total**: se divide entre los slots, así
que cada llamada dispone de `CTX_SIZE / PARALLEL` tokens (8192 en el ejemplo).
Un juicio con 5 candidatos ronda los 5 mil tokens de entrada, por lo que cada
slot debe pasar de ese valor. La concurrencia del juez se ajusta sola a
`LLAMA_CHAT_PARALLEL` (ver `AI_JUDGE_CONCURRENCY`), así que subir los slots
acelera la propagación sin tocar nada más. Más contexto consume más VRAM; si ya
está casi llena, baja el paralelismo o usa una cuantización menor. Sin estas
variables, llama.cpp elige un contexto automático que puede quedar pequeño.

Considera también la salida: cada slot debe alcanzar para la entrada más
`LLAMACPP_MAX_OUTPUT_TOKENS` (4096 por defecto, incluido el razonamiento de
Gemma 4). Medido en el servidor con una RTX 5070 de 12 GB:
`LLAMA_CHAT_PARALLEL=4` con `LLAMA_CHAT_CTX_SIZE=65536` (16384 por slot) cabe en
VRAM y satura la GPU con 4 consultas largas simultáneas, así que más slots no
aumentan el rendimiento.

### Tareas en paralelo

Las tareas asíncronas (generar quiz, generar currículo, extraer documento)
corren en un pool. Con `AI_TASK_CONCURRENCY=0` (por defecto) el pool usa tantos
hilos como slots reporte llama-server en `/props`, así que dos docentes pueden
generar un quiz al mismo tiempo sin esperar a que termine el otro. Si los slots
no se pueden consultar, se usan 4. Un valor positivo es un tope fijo.

```properties
AI_TASK_CONCURRENCY=0
```

Al cambiar el pool se registra `TAREAS_CONCURRENCIA`. La revisión de conceptos
de una tarea de currículo también usa los slots en paralelo; si coincide con
otras tareas, llama-server pone en fila las llamadas que no tengan slot libre.

Para medir dónde se va el tiempo, cada respuesta del chat registra
`LLAMA_CPP_CHAT_RESPUESTA` con `tokensEntrada`, `tokensSalida`, `prefillMs` y
`generacionMs`, y la propagación termina con `REVISION_CONCEPTOS_COMPLETADA`
(duración total y concurrencia usada).

### Límite de salida del chat

`LLAMACPP_MAX_OUTPUT_TOKENS` (4096 por defecto) es un tope de seguridad, no
una cifra que haya que subir. Un fragmento de extracción (1500 caracteres) o un
juicio producen unos cientos de tokens; si se alcanza el tope, el modelo está
repitiendo nodos o razonando. El AI-Service pide `enable_thinking=false` a la
plantilla de chat y, en la extracción, divide en mitades cualquier fragmento
cuya respuesta se trunque. El log `LLAMA_CPP_CHAT_TRUNCADO` muestra los tokens
consumidos y si fueron de razonamiento (`razonamientoChars`).

## Scripts locales

Inicio rápido en Windows:

```cmd
Copy-Item .env.example .env
start-ai-service.cmd
```

Detención:

```cmd
stop-ai-service.cmd
```

### Inicio

Desde Windows CMD:

```cmd
start-ai-service.cmd
```

Desde PowerShell:

```powershell
.\start-ai-service.ps1
```

El script:

1. carga `.env` (y rechaza arrancar si ya hay otro arranque en curso);
2. valida rutas de llama.cpp y GGUF;
3. ejecuta `stop-ai-service.ps1` (clean stop) y archiva los logs anteriores en `logs\<fecha>\`;
4. compila con `mvn clean package` (se omite con `-SkipBuild`);
5. inicia chat en `9931` y embeddings en `9932`, y espera a que respondan;
6. inicia AI-Service en `8000` y verifica su salud;
7. guarda PID locales para detenerlos despues.

Los procesos quedan ocultos y los registros se guardan en:

```text
llama-chat.out.log
llama-chat.err.log
llama-embeddings.out.log
llama-embeddings.err.log
ai-service.out.log
ai-service.err.log
```

Se conservan los últimos 20 arranques en `logs\`. Si la JVM se queda sin
memoria termina de inmediato y deja `logs\*.hprof`; si se cae por otra falla
nativa deja `logs\hs_err_pid*.log`. Para limitar o ampliar la memoria usa
`AI_SERVICE_JAVA_OPTS=-Xmx2g` en `.env`.

### Detener

```cmd
stop-ai-service.cmd
```

El script detiene los PID registrados, lo que escuche en los puertos y cualquier
`java.exe` que use un JAR de `target\`, y espera a que los puertos se liberen:

- `9931`: chat
- `9932`: embeddings
- `8000`: AI-Service

### Mantenerlo en ejecución (servidor)

Los procesos iniciados con `Start-Process` desde una sesión SSH mueren cuando la
sesión se cierra, porque Windows destruye el job de la sesión. Por eso
`start-ai-service.ps1` los crea mediante WMI (`Win32_Process.Create`), fuera de
ese job: llama.cpp y AI-Service siguen corriendo aunque cierres SSH. Cada
proceso queda envuelto en un `cmd.exe /c` que redirige su salida a los logs, y
`stop-ai-service.ps1` cierra el árbol completo.

Eso cubre el cierre de SSH. Para que además se recuperen tras una caída o un
reinicio de Windows, registra el watchdog una vez desde PowerShell como
administrador:

```powershell
.\install-ai-service-task.ps1
```

La tarea `Minerva AI-Service watchdog` corre al iniciar Windows y cada 2
minutos, sin sesión abierta. Revisa la salud de chat, embeddings y AI-Service;
si nada responde, o si algo falla dos revisiones seguidas, reinicia todo con
`start-ai-service.ps1 -SkipBuild`. El historial queda en `logs\watchdog.log`.
Tras `stop-ai-service.ps1` el watchdog no reinicia nada hasta el siguiente
`start-ai-service.ps1`. Para quitarlo: `.\install-ai-service-task.ps1 -Uninstall`.

## Configuracion

Variables principales:

```properties
AI_PROVIDER=llama-cpp
AI_CHAT_PROVIDER=llama-cpp
AI_JUDGE_PROVIDER=llama-cpp
AI_JUDGE_CONCURRENCY=0
AI_SERVICE_PORT=8000
AI_SERVICE_API_KEY=clave-interna-larga
LLAMACPP_CHAT_BASE_URL=http://127.0.0.1:9931/v1
LLAMACPP_EMBEDDINGS_BASE_URL=http://127.0.0.1:9932/v1
LLAMACPP_TIMEOUT=900s
ANTHROPIC_API_KEY=
ANTHROPIC_MODEL=claude-sonnet-4-6
AI_SERVICE_MAX_PDF_BYTES=10485760
AI_SERVICE_MAX_EXTRACTED_CHARS=1000000
```

`ANTHROPIC_API_KEY` solo es necesaria si Claude actúa como chat o juez.
No compartas `AI_SERVICE_API_KEY`, `ANTHROPIC_API_KEY` ni `.env`.

## API principal

### Health

```http
GET /health
```

Devuelve:

```json
{
  "status": "UP",
  "model": "gemma-chat"
}
```

### Extraccion sincrona

```http
POST /documents/extract
X-AI-Service-Key: <clave>
Content-Type: multipart/form-data
```

Campo:

```text
file
```

Respuesta:

```json
{
  "units": [
    {
      "name": "Unidad",
      "topics": [
        {
          "name": "Tema",
          "concepts": [
            { "name": "Concepto" }
          ]
        }
      ]
    }
  ]
}
```

Esta ruta es compatible con el flujo tradicional. El frontend actual prefiere
la ruta asincrona para materias.

### Extraccion asincrona de materia

```http
POST /v1/tareas/document-extract
X-AI-Service-Key: <clave>
Content-Type: multipart/form-data
```

Campo:

```text
file
```

Respuesta inicial:

```json
{
  "tareaId": "uuid"
}
```

Consultar:

```http
GET /v1/tareas/{tareaId}
X-AI-Service-Key: <clave>
```

Estados:

```text
EN_COLA
PROCESANDO
COMPLETADA
ERROR
```

El campo `progreso` informa:

- documento validado;
- temario localizado;
- cantidad de fragmentos;
- fragmento actual;
- fusion y validacion.

#### Qué se extrae

Solo se extrae lo que aparece en el **temario** del plan de estudios; no la
caracterización, intención didáctica, competencias, actividades de aprendizaje,
prácticas, proyecto, evaluación ni fuentes de información. Se aplican tres capas:

1. **Recorte previo.** `SyllabusSectionLocator` busca el encabezado del temario
   (`Temario`, `Contenido temático`, `Temas y subtemas`, `Unidades temáticas`...,
   como línea completa) y toma el texto hasta la siguiente sección: la numerada
   siguiente (`6. Temario` → `7.`) o un encabezado conocido (`Actividades de
   aprendizaje`, `Proyecto de asignatura`...). Quita encabezados y pies de
   página repetidos. Solo ese texto llega al modelo (en el plan de ejemplo de
   TecNM, ~1.7 mil de ~23 mil caracteres). Se registra `TEMARIO_LOCALIZADO`.
2. **Prompt.** Limita el alcance al temario e indica cómo mapear los niveles:
   con columnas `Unidad / Temas / Subtemas` son unidad / tema / concepto; con
   solo `Temas / Subtemas`, cada tema numerado es una unidad, los subtemas
   `1.1` son temas y los `1.1.1` conceptos (un subtema sin subniveles es tema y
   concepto a la vez).
3. **Filtro.** Al fusionar, se descartan nombres que coincidan exactamente con
   secciones administrativas (`Actividades de aprendizaje`, `Intención
   didáctica`...).

Si el documento no tiene un encabezado de temario reconocible (otro formato u
otra institución) se registra `TEMARIO_NO_LOCALIZADO` y se analiza todo el texto,
con las capas 2 y 3 como única restricción. Para ampliar los formatos, agrega el
encabezado a `HEADING` en `SyllabusSectionLocator`. Con proveedores que leen el
PDF completo (Claude) solo aplican las capas 2 y 3.

Cancelar:

```http
DELETE /v1/tareas/{tareaId}
X-AI-Service-Key: <clave>
```

Cancelar quita la tarea e interrumpe su hilo: la llamada en curso a llama.cpp
se corta (llama.cpp deja de generar al cerrarse la conexión), no se reintenta y
el servicio queda libre para la siguiente tarea. Se registra `TAREA_CANCELADA`
y, cuando el hilo termina, `TAREA_DETENIDA`.

### Alimentación de conceptos del grupo

```http
POST /v1/tareas
X-AI-Service-Key: <clave>
Content-Type: application/json
```

```json
{
  "tipo": "CURRICULUM_GENERATE",
  "datos": {
    "grupoId": "uuid",
    "materiaNombre": "Ingeniería de Software",
    "arbol": { "id": "…", "tipo": "materia", "nombre": "…", "hijos": [] },
    "fuentes": [
      { "documentoId": "…", "checksumSha256": "…", "nombre": "guia.pdf" }
    ],
    "fuentesProcesadas": [],
    "modoFusion": "conservadora",
    "correlacionesRag": [
      {
        "nodoId": "id-del-concepto-en-el-arbol",
        "documentoId": "…",
        "documentoNombre": "guia.pdf",
        "indiceFragmento": 8,
        "texto": "…",
        "textoAnterior": "…",
        "textoPosterior": "…",
        "distancia": 0.0,
        "origen": "LEXICA_DEFINICION"
      }
    ]
  }
}
```

`correlacionesRag` lo calcula Minerva API; `nodoId` es el ID del concepto en el
árbol enviado y `origen` es `LEXICA_DEFINICION`, `LEXICA` o `VECTORIAL`. Los
candidatos de cada concepto llegan ya ordenados por prioridad (máximo 5).

La consulta de estado es la misma (`GET /v1/tareas/{tareaId}`). Mientras corre,
`progreso` muestra `Verificando [concepto] n/total`. El resultado trae el
`arbol` con el contenido agregado (`origen: "ia"`, pendiente de revisión),
`fuentesProcesadas` y `errores` (`SIN_INFORMACION_RELEVANTE`,
`CONCEPTOS_NO_REVISADOS`).

`POST /curriculum/generate` (multipart, campo `request`) ejecuta el mismo
proceso de forma síncrona.

### Embeddings

```http
POST /v1/rag/embeddings
X-AI-Service-Key: <clave>
Content-Type: application/json
```

```json
{
  "texts": [
    "Unidad: Redes",
    "Tema: DNS"
  ]
}
```

Devuelve vectores de 768 dimensiones.

### Ingesta RAG

```http
POST /v1/rag/documents/ingest
X-AI-Service-Key: <clave>
Content-Type: multipart/form-data
```

Campo `file`. Extrae el texto, lo divide en fragmentos de 1000 caracteres con
100 de solapamiento y devuelve cada fragmento con su embedding. Minerva API
los guarda en `conocimiento_grupo` y reutiliza el resultado por checksum.

## Levantar

Desde Windows:

```cmd
cd C:\Tec\Combo\Proyecto\ai-service-repo
start-ai-service.cmd
```

O directamente:

```powershell
cd C:\Tec\Combo\Proyecto\ai-service-repo
mvn spring-boot:run
```

La segunda forma requiere que los servidores llama.cpp ya estén activos.

Verificar:

```powershell
Invoke-RestMethod http://127.0.0.1:8000/health
Invoke-RestMethod http://127.0.0.1:9931/health
Invoke-RestMethod http://127.0.0.1:9932/health
```

Seguir logs:

```powershell
Get-Content ai-service.out.log -Tail 100 -Wait
Get-Content llama-chat.err.log -Tail 100 -Wait
Get-Content llama-embeddings.err.log -Tail 100 -Wait
```
