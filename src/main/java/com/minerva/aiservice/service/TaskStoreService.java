package com.minerva.aiservice.service;

import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.OptionalInt;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import com.minerva.aiservice.dto.CurriculumGenerationRequest;
import com.minerva.aiservice.dto.CurriculumGenerationResponse;
import com.minerva.aiservice.dto.DocumentExtractionResponse;
import com.minerva.aiservice.dto.QuizGenerationRequest;
import com.minerva.aiservice.dto.QuizGenerationResponse;
import com.minerva.aiservice.dto.TaskDtos;

import jakarta.annotation.PreDestroy;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Service
public class TaskStoreService {
    private static final long TTL_SECONDS = 30 * 60;
    private static final Logger LOGGER =
            Logger.getLogger(TaskStoreService.class.getName());

    private final Map<String, TaskRecord> tasks = new ConcurrentHashMap<>();
    private final ThreadPoolExecutor executor;
    private final CurriculumGenerationService curriculumGenerationService;
    private final QuizGenerationService quizGenerationService;
    private final DocumentExtractionService documentExtractionService;
    private final ObjectMapper objectMapper;
    private final AiModelClient chatClient;
    private final int configuredConcurrency;

    /** Una tarea a la vez, para pruebas. */
    public TaskStoreService(
            CurriculumGenerationService curriculumGenerationService,
            QuizGenerationService quizGenerationService,
            DocumentExtractionService documentExtractionService,
            ObjectMapper objectMapper) {
        this(curriculumGenerationService, quizGenerationService,
                documentExtractionService, objectMapper, null, 1);
    }

    /**
     * Las tareas corren en paralelo hasta {@code ai.tasks.concurrency}. Con 0
     * (automático) se usan tantas como slots tenga llama-server (--parallel),
     * para que cada tarea tenga un slot y ninguna espere a que termine otra.
     */
    @Autowired
    public TaskStoreService(
            CurriculumGenerationService curriculumGenerationService,
            QuizGenerationService quizGenerationService,
            DocumentExtractionService documentExtractionService,
            ObjectMapper objectMapper,
            AiModelClient chatClient,
            @Value("${ai.tasks.concurrency:0}") int configuredConcurrency) {
        this.curriculumGenerationService = curriculumGenerationService;
        this.quizGenerationService = quizGenerationService;
        this.documentExtractionService = documentExtractionService;
        this.objectMapper = objectMapper;
        this.chatClient = chatClient;
        this.configuredConcurrency = configuredConcurrency;
        AtomicInteger threadNumber = new AtomicInteger();
        this.executor = new ThreadPoolExecutor(
                1, 1, 60, TimeUnit.SECONDS, new LinkedBlockingQueue<>(),
                runnable -> {
                    Thread thread = new Thread(
                            runnable, "tarea-ia-" + threadNumber.incrementAndGet());
                    thread.setDaemon(true);
                    return thread;
                });
        this.executor.allowCoreThreadTimeOut(true);
    }

    /**
     * Ajusta el pool antes de cada tarea: los slots solo se conocen cuando
     * llama-server responde, y puede arrancar después que este servicio.
     */
    synchronized int adjustConcurrency() {
        OptionalInt slots = chatClient == null
                ? OptionalInt.empty()
                : chatClient.maxConcurrentRequests();
        int target = chatClient == null && configuredConcurrency > 0
                ? configuredConcurrency
                : CurriculumGenerationService.effectiveConcurrency(
                        configuredConcurrency, slots);
        int current = executor.getMaximumPoolSize();
        if (target > current) {
            executor.setMaximumPoolSize(target);
            executor.setCorePoolSize(target);
        } else if (target < current) {
            executor.setCorePoolSize(target);
            executor.setMaximumPoolSize(target);
        }
        if (target != current) {
            LOGGER.log(Level.INFO,
                    "TAREAS_CONCURRENCIA: tareasEnParalelo={0}, slotsLlama={1}",
                    new Object[]{target,
                            slots.isPresent() ? slots.getAsInt() : "desconocidos"});
        }
        return target;
    }

    public TaskDtos.CreateResponse create(TaskDtos.CreateRequest request) {
        if (request == null
                || request.tipo() == null
                || request.datos() == null
                || !request.datos().isObject()) {
            throw new InvalidTaskRequestException(
                    "Tipo de tarea no valido o datos incompletos.");
        }
        String tipo = request.tipo().toUpperCase(Locale.ROOT);
        if ("CURRICULUM_GENERATE".equals(tipo)) {
            curriculumRequest(request.datos());
        } else if ("QUIZ_GENERATE".equals(tipo)) {
            quizRequest(request.datos());
        } else {
            throw new InvalidTaskRequestException("Tipo de tarea no valido.");
        }

        purgeExpired();
        String tareaId = UUID.randomUUID().toString();
        TaskRecord record = new TaskRecord(
                tareaId,
                request.tipo().toUpperCase(Locale.ROOT),
                "EN_COLA",
                "Esperando procesamiento",
                null,
                null,
                Instant.now().plusSeconds(TTL_SECONDS),
                null);
        tasks.put(tareaId, record);
        LOGGER.log(Level.INFO,
                "TAREA_CREADA: tareaId={0}, tipo={1}",
                new Object[]{tareaId, record.tipo});

        adjustConcurrency();
        Future<?> future = executor.submit(guarded(record, () -> {
            if ("QUIZ_GENERATE".equals(record.tipo)) {
                runQuizTask(record, request.datos());
            } else {
                runCurriculumTask(record, request.datos());
            }
        }));
        storeFuture(tareaId, record, future);
        return new TaskDtos.CreateResponse(tareaId);
    }

    public TaskDtos.CreateResponse createDocumentExtraction(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new InvalidTaskRequestException(
                    "El documento para extraer es obligatorio.");
        }
        MultipartFile upload;
        try {
            upload = InMemoryMultipartFile.copyOf(file);
        } catch (IOException exception) {
            throw new InvalidTaskRequestException(
                    "No se pudo leer el documento recibido.");
        }
        purgeExpired();
        String tareaId = UUID.randomUUID().toString();
        TaskRecord record = new TaskRecord(
                tareaId,
                "DOCUMENT_EXTRACTION",
                "EN_COLA",
                "Documento recibido",
                null,
                null,
                Instant.now().plusSeconds(TTL_SECONDS),
                null);
        tasks.put(tareaId, record);
        adjustConcurrency();
        Future<?> future = executor.submit(guarded(record, () -> {
            update(record.tareaId, "PROCESANDO",
                    "Extrayendo estructura curricular", null, null);
            try {
                DocumentExtractionResponse response =
                        documentExtractionService.extract(
                                upload,
                                message -> update(
                                        record.tareaId,
                                        "PROCESANDO",
                                        message,
                                        null,
                                        null));
                update(record.tareaId, "COMPLETADA",
                        "Extraccion terminada", null, response);
            } catch (RuntimeException exception) {
                if (stoppedByCancellation(record, exception)) {
                    return;
                }
                LOGGER.log(Level.WARNING,
                        "DOCUMENT_EXTRACTION_ERROR: tareaId={0}, tipoError={1}, mensaje={2}",
                        new Object[]{record.tareaId,
                                exception.getClass().getSimpleName(),
                                exception.getMessage()});
                update(record.tareaId, "ERROR",
                        "La extraccion termino con un error",
                        exception.getMessage(),
                        null);
            }
        }));
        storeFuture(tareaId, record, future);
        return new TaskDtos.CreateResponse(tareaId);
    }

    public TaskDtos.StatusResponse get(String tareaId) {
        purgeExpired();
        TaskRecord record = tasks.get(tareaId);
        if (record == null) {
            throw new TaskNotFoundException(
                    "La tarea no existe o ya vencio.");
        }
        return record.toStatus();
    }

    public void delete(String tareaId) {
        TaskRecord record = tasks.get(tareaId);
        if (record == null) {
            return;
        }
        if (record.future != null) {
            record.future.cancel(true);
        }
        tasks.remove(tareaId);
        LOGGER.log(Level.INFO,
                "TAREA_CANCELADA: tareaId={0}, tipo={1}",
                new Object[]{tareaId, record.tipo});
    }

    private void runQuizTask(TaskRecord record, JsonNode datos) {
        update(record.tareaId, "PROCESANDO",
                "Analizando conceptos con contenido", null, null);
        try {
            QuizGenerationRequest request = quizRequest(datos);
            LOGGER.log(Level.INFO,
                    "QUIZ_TAREA_INICIO: tareaId={0}, conceptos={1}, promptChars={2}",
                    new Object[]{record.tareaId,
                            request.concepts().size(),
                            request.prompt().length()});
            QuizGenerationResponse response =
                    quizGenerationService.generate(
                            request,
                            progress -> updateWithAvance(
                                    record.tareaId,
                                    progress.mensaje(),
                                    new TaskDtos.Avance(
                                            progress.etapa().name(),
                                            progress.actual(),
                                            progress.total(),
                                            progress.advertencias())));
            LOGGER.log(Level.INFO,
                    "QUIZ_TAREA_COMPLETADA: tareaId={0}, preguntas={1}",
                    new Object[]{record.tareaId,
                            response.questions().size()});
            update(record.tareaId, "COMPLETADA",
                    "Preguntas generadas", null, response);
        } catch (RuntimeException exception) {
            failTask(record, exception, "La generacion termino con un error");
        }
    }

    private void runCurriculumTask(TaskRecord record, JsonNode datos) {
        update(record.tareaId, "PROCESANDO",
                "Preparando la revision de conceptos", null, null);
        try {
            CurriculumGenerationRequest request =
                    curriculumRequest(datos);
            LOGGER.log(Level.INFO,
                    "TAREA_CURRICULO_INICIO: tareaId={0}, grupoId={1}, candidatos={2}",
                    new Object[]{record.tareaId, request.grupoId(),
                            request.correlacionesRag().size()});
            var response =
                    curriculumGenerationService.generate(
                            request,
                            progress -> update(
                                    record.tareaId,
                                    "PROCESANDO",
                                    progress,
                                    null,
                                    null));
            if (!response.errores().isEmpty()
                    && response.fuentesProcesadas().isEmpty()) {
                String errorMessage = response.errores().stream()
                        .map(CurriculumGenerationResponse.ErrorDetalle::mensaje)
                        .filter(message -> message != null && !message.isBlank())
                        .findFirst()
                        .orElse("La generacion termino con un error.");
                update(record.tareaId, "ERROR",
                        null, errorMessage, null);
                return;
            }
            update(record.tareaId, "COMPLETADA",
                    "Generacion terminada", null, response);
        } catch (RuntimeException exception) {
            failTask(record, exception, null);
        }
    }

    /**
     * Los run*Task solo atrapan RuntimeException; un Error (p. ej. StackOverflowError)
     * dejaría la tarea en PROCESANDO para siempre.
     */
    private Runnable guarded(TaskRecord record, Runnable task) {
        return () -> {
            try {
                task.run();
            } catch (Throwable throwable) {
                LOGGER.log(Level.SEVERE,
                        "TAREA_FALLA_GRAVE: tareaId=" + record.tareaId
                                + ", tipo=" + record.tipo,
                        throwable);
                update(record.tareaId, "ERROR", null,
                        "El servicio de IA tuvo una falla interna. Intenta de nuevo.",
                        null);
                if (throwable instanceof VirtualMachineError fatal) {
                    throw fatal;
                }
            }
        };
    }

    /**
     * delete() ya quitó la tarea e interrumpió su hilo; cualquier fallo que siga
     * a esa interrupción es consecuencia de cancelar, no un error del modelo.
     */
    private boolean stoppedByCancellation(
            TaskRecord record,
            RuntimeException exception) {
        if (!(exception instanceof CancellationException)
                && !Thread.currentThread().isInterrupted()) {
            return false;
        }
        LOGGER.log(Level.INFO,
                "TAREA_DETENIDA: tareaId={0}, tipo={1}",
                new Object[]{record.tareaId, record.tipo});
        return true;
    }

    /** Detalle técnico al log; al usuario, solo un mensaje comprensible. */
    private void failTask(
            TaskRecord record,
            RuntimeException exception,
            String progress) {
        if (stoppedByCancellation(record, exception)) {
            return;
        }
        if (exception instanceof PromptScopeGuard.PromptOutOfScopeException outOfScope) {
            // Caso esperado, no una falla: la etapa FUERA_DE_ALCANCE permite al cliente
            // mostrarlo como orientación en lugar de error.
            LOGGER.log(Level.INFO, "TAREA_PROMPT_FUERA_DE_ALCANCE: tareaId={0}, tipo={1}, motivo={2}",
                    new Object[]{record.tareaId, record.tipo, outOfScope.motivo()});
            tasks.computeIfPresent(record.tareaId, (id, current) -> new TaskRecord(
                    current.tareaId,
                    current.tipo,
                    "ERROR",
                    progress,
                    outOfScope.getMessage(),
                    current.resultado,
                    Instant.now().plusSeconds(TTL_SECONDS),
                    current.future,
                    new TaskDtos.Avance("FUERA_DE_ALCANCE", null, null, List.of())));
            return;
        }
        LOGGER.log(Level.WARNING,
                "TAREA_ERROR: tareaId=" + record.tareaId
                        + ", tipo=" + record.tipo
                        + ", tipoError=" + exception.getClass().getSimpleName()
                        + ", detalle=" + exception.getMessage(),
                exception);
        update(record.tareaId, "ERROR", progress,
                UserFacingErrors.message(exception), null);
    }

    private QuizGenerationRequest quizRequest(JsonNode datos) {
        String prompt = text(datos, "prompt");
        if (prompt.isBlank()) {
            throw new InvalidTaskRequestException(
                    "El campo datos.prompt es obligatorio.");
        }
        JsonNode arbol = datos.get("arbol");
        if (arbol == null || !arbol.isObject()) {
            throw new InvalidTaskRequestException(
                    "El campo datos.arbol es obligatorio.");
        }

        List<QuizGenerationRequest.ConceptInput> concepts =
                new ArrayList<>();
        collectQuizConcepts(arbol, NodeKind.INFER, QuizNodeContext.ROOT, 1, concepts);
        if (concepts.stream().noneMatch(
                QuizGenerationRequest.ConceptInput::hasContent)) {
            throw new InvalidTaskRequestException(
                    "No hay conceptos con contenido relacionado.");
        }
        List<QuizGenerationRequest.ContextInput> context = new ArrayList<>();
        JsonNode ragContext = datos.get("contextoRag");
        if (ragContext != null && ragContext.isArray()) {
            for (JsonNode item : ragContext) {
                String source = text(item, "source");
                String content = text(item, "text");
                if (!source.isBlank() && !content.isBlank()) {
                    context.add(new QuizGenerationRequest.ContextInput(source, content));
                }
            }
        }
        return new QuizGenerationRequest(prompt, concepts, context);
    }

    private enum NodeKind { INFER, UNIDAD, TEMA, CONCEPTO }

    /** Unidad y tema en los que está el nodo que se recorre. */
    private record QuizNodeContext(
            String unidadId,
            String unidadNombre,
            Integer unidadNumero,
            String temaId,
            String temaNombre,
            Integer temaNumero) {
        static final QuizNodeContext ROOT =
                new QuizNodeContext("", "", null, "", "", null);
    }

    /**
     * Recorre el árbol conservando unidad y tema de cada concepto. Acepta la
     * forma del catálogo (unidades/temas/conceptos) y la de nodos con "tipo"
     * e "hijos". El número viene en "numero" u "orden"; si falta, se usa la
     * posición entre sus hermanos.
     */
    private void collectQuizConcepts(
            JsonNode node,
            NodeKind declared,
            QuizNodeContext context,
            int position,
            List<QuizGenerationRequest.ConceptInput> concepts) {
        if (node == null || !node.isObject()) {
            return;
        }
        NodeKind kind = declared == NodeKind.INFER ? inferKind(node) : declared;
        QuizNodeContext childContext = context;
        if (kind == NodeKind.UNIDAD) {
            childContext = new QuizNodeContext(
                    text(node, "id"), text(node, "nombre"),
                    number(node, position), "", "", null);
        } else if (kind == NodeKind.TEMA) {
            childContext = new QuizNodeContext(
                    context.unidadId(), context.unidadNombre(),
                    context.unidadNumero(),
                    text(node, "id"), text(node, "nombre"),
                    number(node, position));
        } else if (kind == NodeKind.CONCEPTO) {
            addQuizConcept(node, context, concepts);
        }
        collectQuizChildren(node.get("hijos"), NodeKind.INFER, childContext, concepts);
        collectQuizChildren(node.get("unidades"), NodeKind.UNIDAD, childContext, concepts);
        collectQuizChildren(node.get("temas"), NodeKind.TEMA, childContext, concepts);
        collectQuizChildren(node.get("conceptos"), NodeKind.CONCEPTO, childContext, concepts);
    }

    private static NodeKind inferKind(JsonNode node) {
        String tipo = text(node, "tipo").toLowerCase(Locale.ROOT);
        if ("unidad".equals(tipo)) {
            return NodeKind.UNIDAD;
        }
        if ("tema".equals(tipo)) {
            return NodeKind.TEMA;
        }
        if ("concepto".equals(tipo) || "subtema".equals(tipo)
                || (node.has("contenidos") && node.get("contenidos").isArray())) {
            return NodeKind.CONCEPTO;
        }
        return NodeKind.INFER;
    }

    private static void addQuizConcept(
            JsonNode node,
            QuizNodeContext context,
            List<QuizGenerationRequest.ConceptInput> concepts) {
        String id = text(node, "id");
        String name = text(node, "nombre");
        if (id.isBlank() || name.isBlank()) {
            return;
        }
        JsonNode contenido = node.get("contenido");
        if (contenido == null) {
            contenido = node.get("contenidos");
        }
        List<QuizGenerationRequest.ContentInput> content = new ArrayList<>();
        if (contenido != null && contenido.isArray()) {
            for (JsonNode item : contenido) {
                String description = text(item, "descripcion");
                if (!description.isBlank()) {
                    content.add(new QuizGenerationRequest.ContentInput(description));
                }
            }
        }
        concepts.add(new QuizGenerationRequest.ConceptInput(
                id, name, content,
                context.temaId(), context.temaNombre(), context.temaNumero(),
                context.unidadId(), context.unidadNombre(), context.unidadNumero()));
    }

    private void collectQuizChildren(
            JsonNode children,
            NodeKind kind,
            QuizNodeContext context,
            List<QuizGenerationRequest.ConceptInput> concepts) {
        if (children == null || !children.isArray()) {
            return;
        }
        int position = 0;
        for (JsonNode child : children) {
            if (child != null && child.isObject()
                    && child.has("activo") && child.get("activo").isBoolean()
                    && !child.get("activo").asBoolean()) {
                continue;
            }
            position++;
            collectQuizConcepts(child, kind, context, position, concepts);
        }
    }

    private static Integer number(JsonNode node, int position) {
        for (String field : List.of("numero", "orden")) {
            JsonNode value = node.get(field);
            if (value != null && value.isIntegralNumber() && value.asInt() > 0) {
                return value.asInt();
            }
        }
        return position;
    }

    private CurriculumGenerationRequest curriculumRequest(JsonNode datos) {
        JsonNode arbol = datos.get("arbol");
        if (arbol == null || !arbol.isObject()) {
            throw new InvalidTaskRequestException(
                    "El campo datos.arbol es obligatorio.");
        }

        String grupoId = text(datos, "grupoId");
        if (grupoId.isBlank()) {
            throw new InvalidTaskRequestException(
                    "El campo datos.grupoId es obligatorio.");
        }
        String materiaNombre = text(datos, "materiaNombre");
        if (materiaNombre.isBlank()) {
            JsonNode root = datos.get("arbol");
            materiaNombre = root != null && root.isObject()
                    ? text(root, "nombre")
                    : "";
        }
        if (materiaNombre.isBlank()) {
            throw new InvalidTaskRequestException(
                    "El campo datos.materiaNombre es obligatorio.");
        }

        List<CurriculumGenerationRequest.FuenteNueva> fuentes =
                new ArrayList<>();
        JsonNode fuentesNode = datos.get("fuentes");
        if (fuentesNode != null && fuentesNode.isArray()) {
            for (JsonNode fuente : fuentesNode) {
                fuentes.add(new CurriculumGenerationRequest.FuenteNueva(
                        text(fuente, "documentoId"),
                        text(fuente, "checksumSha256"),
                        text(fuente, "nombre")));
            }
        }

        List<CurriculumGenerationRequest.FuenteProcesada> processed =
                new ArrayList<>();
        JsonNode processedNode = datos.get("fuentesProcesadas");
        if (processedNode != null && processedNode.isArray()) {
            for (JsonNode fuente : processedNode) {
                processed.add(new CurriculumGenerationRequest.FuenteProcesada(
                        text(fuente, "documentoId"),
                        text(fuente, "checksumSha256")));
            }
        }

        List<CurriculumGenerationRequest.CorrelacionRag> correlations =
                new ArrayList<>();
        JsonNode correlationsNode = datos.get("correlacionesRag");
        if (correlationsNode != null && correlationsNode.isArray()) {
            for (JsonNode correlation : correlationsNode) {
                correlations.add(
                        new CurriculumGenerationRequest.CorrelacionRag(
                                text(correlation, "nodoId"),
                                text(correlation, "documentoId"),
                                text(correlation, "documentoNombre"),
                                correlation.path("indiceFragmento").asInt(-1),
                                text(correlation, "texto"),
                                text(correlation, "textoAnterior"),
                                text(correlation, "textoPosterior"),
                                correlation.path("distancia").asDouble(),
                                text(correlation, "origen")));
            }
        }

        return new CurriculumGenerationRequest(
                grupoId,
                arbol,
                materiaNombre,
                fuentes,
                processed,
                text(datos, "modoFusion"),
                correlations);
    }

    private void storeFuture(
            String tareaId,
            TaskRecord localRecord,
            Future<?> future) {
        localRecord.future = future;
        tasks.computeIfPresent(tareaId, (id, record) ->
                new TaskRecord(
                        record.tareaId,
                        record.tipo,
                        record.estado,
                        record.progreso,
                        record.error,
                        record.resultado,
                        record.expiresAt,
                        future,
                        record.avance));
    }

    private void update(
            String tareaId,
            String estado,
            String progreso,
            String error,
            Object resultado) {
        tasks.computeIfPresent(tareaId, (id, record) ->
                new TaskRecord(
                        record.tareaId,
                        record.tipo,
                        estado,
                        progreso,
                        error,
                        resultado == null
                                ? record.resultado
                                : objectMapper.valueToTree(resultado),
                        Instant.now().plusSeconds(TTL_SECONDS),
                        record.future,
                        record.avance));
    }

    /** Avance por etapas: el texto legible y la parte medible. */
    private void updateWithAvance(
            String tareaId,
            String progreso,
            TaskDtos.Avance avance) {
        tasks.computeIfPresent(tareaId, (id, record) ->
                new TaskRecord(
                        record.tareaId,
                        record.tipo,
                        "PROCESANDO",
                        progreso,
                        null,
                        record.resultado,
                        Instant.now().plusSeconds(TTL_SECONDS),
                        record.future,
                        avance));
    }

    /** El TTL cuenta desde la última actualización y nunca purga tareas en curso. */
    private void purgeExpired() {
        Instant now = Instant.now();
        tasks.entrySet().removeIf(entry -> {
            TaskRecord record = entry.getValue();
            boolean running = record.future != null && !record.future.isDone();
            return !running && record.expiresAt.isBefore(now);
        });
    }

    private static String text(JsonNode node, String field) {
        if (node == null || !node.isObject()) {
            return "";
        }
        JsonNode value = node.get(field);
        return value != null && value.isString()
                ? value.asString().trim()
                : "";
    }

    @PreDestroy
    public void destroy() {
        executor.shutdownNow();
    }

    public static class InvalidTaskRequestException extends RuntimeException {
        public InvalidTaskRequestException(String message) {
            super(message);
        }
    }

    public static class TaskNotFoundException extends RuntimeException {
        public TaskNotFoundException(String message) {
            super(message);
        }
    }

    private static final class TaskRecord {
        private final String tareaId;
        private final String tipo;
        private final String estado;
        private final String progreso;
        private final String error;
        private final JsonNode resultado;
        private final Instant expiresAt;
        private final TaskDtos.Avance avance;
        private Future<?> future;

        private TaskRecord(
                String tareaId,
                String tipo,
                String estado,
                String progreso,
                String error,
                JsonNode resultado,
                Instant expiresAt,
                Future<?> future) {
            this(tareaId, tipo, estado, progreso, error,
                    resultado, expiresAt, future, null);
        }

        private TaskRecord(
                String tareaId,
                String tipo,
                String estado,
                String progreso,
                String error,
                JsonNode resultado,
                Instant expiresAt,
                Future<?> future,
                TaskDtos.Avance avance) {
            this.tareaId = tareaId;
            this.tipo = tipo;
            this.estado = estado;
            this.progreso = progreso;
            this.error = error;
            this.resultado = resultado;
            this.expiresAt = expiresAt;
            this.future = future;
            this.avance = avance;
        }

        private TaskDtos.StatusResponse toStatus() {
            return new TaskDtos.StatusResponse(
                    tareaId,
                    tipo,
                    estado,
                    progreso,
                    resultado,
                    error,
                    avance);
        }
    }

}
