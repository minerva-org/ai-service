# Minerva AI-Service

Servicio privado de IA construido con Spring Boot. Atiende operaciones de
Minerva API sin exponer PostgreSQL, MinIO ni credenciales internas.

La integración actual combina dos proveedores locales separados:

- `llama.cpp Chat`: genera y transforma JSON curricular.
- `llama.cpp Embeddings`: convierte fragmentos y nombres curriculares en vectores.
- Ollama y Claude: proveedores alternativos conservados en el código.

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

Esta entrega integra completamente el primer flujo:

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

La integración RAG de fuentes dentro de grupos está preparada en el backend,
pero no forma parte del flujo terminado de esta revisión.

## Arquitectura

```mermaid
flowchart LR
    Browser[Frontend] --> API[Minerva Spring Boot API]
    API -->|X-AI-Service-Key| AI[Minerva AI-Service]
    AI --> Chat[llama.cpp Chat :9931]
    AI --> Embed[llama.cpp Embeddings :9932]
    API --> DB[(PostgreSQL + pgvector)]
    API --> S3[(MinIO/S3)]

    Chat --> AI
    Embed --> AI
```

### Responsabilidades

| Componente | Responsabilidad |
|---|---|
| Frontend | Iniciar tareas, mostrar progreso y permitir revisión |
| Minerva API | Autorización, almacenamiento, persistencia y tareas |
| AI-Service | Extracción, chunking, llamadas IA y validación |
| llama.cpp Chat | Generar jerarquía curricular JSON |
| llama.cpp Embeddings | Vectorizar unidad, tema, concepto y consultas futuras |
| PostgreSQL/pgvector | Conservar nodos y vectores `768` |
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

La configuración actual utiliza:

```text
CHUNK_SIZE = 1500 caracteres
CHUNK_OVERLAP = 150 caracteres
```

El solapamiento conserva contexto entre fragmentos consecutivos y evita que
una unidad, tema o concepto quede cortado entre dos llamadas al modelo.

## Embeddings

Se usa un modelo de embeddings independiente del chat.

La tabla `conocimiento_materia` conserva:

- materia;
- documento asociado;
- tipo de nodo;
- ID del nodo;
- ruta semántica;
- texto representativo;
- embedding `VECTOR(768)`;
- modelo utilizado.

Ejemplo de ruta:

```text
Unidad: Servicios de Red
/ Tema: Servicios de Internet
/ Concepto: DNS
```

Los embeddings se generan por lotes de hasta 32 nodos.

Actualmente este embedding aplica al **arbol confirmado de materia**. La
indexación RAG de fuentes dentro de grupos no se considera terminada en esta
revisión.

## Providers

El provider se configura con `AI_PROVIDER`:

```properties
AI_PROVIDER=llama-cpp
AI_PROVIDER=ollama
AI_PROVIDER=claude
```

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

1. carga `.env`;
2. valida rutas de llama.cpp y GGUF;
3. inicia chat en `9931`;
4. inicia embeddings en `9932`;
5. espera a que ambos respondan;
6. construye el JAR;
7. inicia AI-Service en `8000`;
8. verifica salud de chat, embeddings y AI-Service;
9. guarda PID locales para detenerlos despues.

Los procesos quedan ocultos y los registros se guardan en:

```text
llama-chat.out.log
llama-chat.err.log
llama-embeddings.out.log
llama-embeddings.err.log
ai-service.out.log
ai-service.err.log
```

### Detener

```cmd
stop-ai-service.cmd
```

El script puede detener por PID registrado o por los puertos:

- `9931`: chat
- `9932`: embeddings
- `8000`: AI-Service

## Configuracion

Variables principales:

```properties
AI_PROVIDER=llama-cpp
AI_SERVICE_PORT=8000
AI_SERVICE_API_KEY=clave-interna-larga
LLAMACPP_CHAT_BASE_URL=http://127.0.0.1:9931/v1
LLAMACPP_EMBEDDINGS_BASE_URL=http://127.0.0.1:9932/v1
LLAMACPP_TIMEOUT=900s
AI_SERVICE_MAX_PDF_BYTES=10485760
AI_SERVICE_MAX_EXTRACTED_CHARS=1000000
```

No compartas `AI_SERVICE_API_KEY` ni `.env`.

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
- cantidad de fragmentos;
- fragmento actual;
- fusion y validacion.

Cancelar:

```http
DELETE /v1/tareas/{tareaId}
X-AI-Service-Key: <clave>
```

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

Actualmente el backend persiste el resultado para grupos solo en codigo
preparatorio. El flujo de materia es el integrado y validado en esta revision.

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
