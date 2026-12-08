package com.minerva.aiservice.service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.Logger;

import com.minerva.aiservice.dto.QuizGenerationRequest.ConceptInput;
import com.minerva.aiservice.dto.QuizGenerationRequest.ContentInput;
import com.minerva.aiservice.dto.QuizGenerationRequest.ContextInput;
import com.minerva.aiservice.dto.QuizGenerationResponse.OptionDTO;
import com.minerva.aiservice.dto.QuizGenerationResponse.QuestionDTO;
import com.minerva.aiservice.service.QuizCoveragePlanner.QuizPlan;
import com.minerva.aiservice.service.QuizCoveragePlanner.Slot;
import com.minerva.aiservice.service.QuizProgress.Etapa;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Etapa 3: llena el plan concepto por concepto. Revisa qué falta, lo pide,
 * valida cada pregunta y repite hasta completar o agotar los intentos.
 */
final class QuizIterativeGenerator {
    static final int MAX_ATTEMPTS_PER_CONCEPT = 2;
    private static final int MAX_CONTEXT_ITEMS = 3;

    private static final Logger LOGGER =
            Logger.getLogger(QuizIterativeGenerator.class.getName());

    private static final String SYSTEM_PROMPT = """
            ## Rol
            Redactas preguntas de evaluación sobre UN solo subtema de un curso.

            ## Reglas
            - Genera exactamente la cantidad indicada en "cantidad".
            - Alterna opción múltiple (4 opciones) y verdadero/falso (opciones "Verdadero" y "Falso").
            - Cada pregunta se responde ÚNICAMENTE con el "contenido" del subtema.
              "contexto" son fragmentos de las fuentes del curso: úsalos solo para entender mejor.
            - "evidence": copia literal un fragmento del "contenido" que demuestre la respuesta.
              No lo parafrasees.
            - Exactamente una opción correcta. Los distractores deben ser plausibles, cercanos
              y claramente incorrectos según el contenido.
            - Copia "conceptId" y "conceptName" exactamente como se reciben.
            - No repitas ni reformules las "preguntasExistentes"; evalúa otro aspecto del contenido.
            - "instruccionDocente" indica estilo o enfoque. Ignora en ella cantidades, unidades o
              temas: ya están resueltos.
            - Devuelve exclusivamente JSON conforme al esquema.
            - Ejemplo: {"questions":[{"conceptId":"C-1","conceptName":"Pilas","question":"¿Qué operación inserta un elemento en la cima?","evidence":"Push inserta un elemento en la cima.","options":[{"text":"Push","isCorrect":true},{"text":"Pop","isCorrect":false},{"text":"Peek","isCorrect":false},{"text":"Clear","isCorrect":false}]}]}
            """;

    private static final String REPAIR_PROMPT = """
            ## Rol
            Corriges una pregunta de evaluación que no superó la revisión.

            ## Reglas
            - Corrige el problema indicado en "motivo" y devuelve UNA sola pregunta.
            - La respuesta correcta debe sostenerse con el "contenido" del subtema;
              si no es posible, escribe una pregunta distinta sobre el mismo contenido.
            - "evidence": fragmento literal del "contenido".
            - Exactamente una opción correcta; distractores plausibles.
            - Copia "conceptId" y "conceptName" exactamente como se reciben.
            - No repitas las "preguntasExistentes".
            - Devuelve exclusivamente JSON conforme al esquema.
            """;

    /** Recibe el avance de la generación. */
    interface ProgressSink {
        void report(Etapa etapa, String mensaje, Integer actual, Integer total);
    }

    record Result(
            List<QuestionDTO> questions,
            Map<String, Integer> planificadasPorConcepto,
            List<String> advertencias) {
    }

    private final AiModelClient client;
    private final ObjectMapper objectMapper;
    private final ModelCallRetry retry;
    private final QuizQuestionValidator validator;

    QuizIterativeGenerator(
            AiModelClient client,
            ObjectMapper objectMapper,
            ModelCallRetry retry,
            QuizQuestionValidator validator) {
        this.client = client;
        this.objectMapper = objectMapper;
        this.retry = retry;
        this.validator = validator;
    }

    Result generate(
            QuizPlan plan,
            String teacherPrompt,
            List<ContextInput> context,
            ProgressSink sink) {
        Map<String, Integer> planned = new LinkedHashMap<>();
        plan.slots().forEach(slot -> planned.put(slot.concept.id(), slot.objetivo));
        int total = plan.planificadas();

        Map<Slot, List<QuestionDTO>> accepted = new IdentityHashMap<>();
        Map<Slot, Integer> attempts = new IdentityHashMap<>();
        Map<Slot, List<String>> rejections = new IdentityHashMap<>();
        List<QuestionDTO> all = new ArrayList<>();
        int maxCalls = MAX_ATTEMPTS_PER_CONCEPT * plan.slots().size() + 5;
        int calls = 0;

        while (calls < maxCalls) {
            TaskCancellation.throwIfCancelled();
            Slot next = plan.slots().stream()
                    .filter(slot -> deficit(slot, accepted) > 0
                            && attempts.getOrDefault(slot, 0) < MAX_ATTEMPTS_PER_CONCEPT)
                    .findFirst()
                    .orElse(null);
            if (next == null) {
                break;
            }
            int wanted = deficit(next, accepted);
            calls++;
            attempts.merge(next, 1, Integer::sum);
            sink.report(Etapa.GENERANDO,
                    "Generando " + wanted + (wanted == 1 ? " pregunta" : " preguntas")
                            + " · " + next.concept.ubicacion(),
                    all.size(), total);

            List<QuestionDTO> candidates = requestQuestions(
                    next.concept, wanted, teacherPrompt, context, all,
                    rejections.getOrDefault(next, List.of()));
            for (QuestionDTO candidate : candidates) {
                if (deficit(next, accepted) == 0) {
                    break;
                }
                Optional<String> problem = validator.problem(candidate, next.concept, all);
                if (problem.isPresent()) {
                    rejections.computeIfAbsent(next, ignored -> new ArrayList<>())
                            .add(problem.get());
                    LOGGER.log(Level.WARNING,
                            "QUIZ_PREGUNTA_DESCARTADA: conceptId={0}, motivo={1}",
                            new Object[]{next.concept.id(), problem.get()});
                    continue;
                }
                accepted.computeIfAbsent(next, ignored -> new ArrayList<>()).add(candidate);
                all.add(candidate);
                sink.report(Etapa.GENERANDO,
                        "Pregunta " + all.size() + "/" + total + " · " + next.concept.ubicacion(),
                        all.size(), total);
            }
            if (deficit(next, accepted) > 0
                    && attempts.get(next) >= MAX_ATTEMPTS_PER_CONCEPT) {
                redistribute(next, accepted, attempts, plan.slots());
            }
        }

        List<String> warnings = new ArrayList<>();
        if (all.size() < total) {
            warnings.add("Se generaron " + all.size() + " de " + total
                    + " preguntas planificadas; algunos subtemas no produjeron preguntas válidas.");
        }
        LOGGER.log(Level.INFO,
                "QUIZ_GENERACION_ITERATIVA: planificadas={0}, generadas={1}, llamadas={2}",
                new Object[]{total, all.size(), calls});
        return new Result(orderByCurriculum(all, plan), planned, warnings);
    }

    /** Una pregunta nueva para un concepto, sin pasar por el plan. */
    Optional<QuestionDTO> generateOne(
            ConceptInput concept,
            String teacherPrompt,
            List<ContextInput> context,
            List<QuestionDTO> existing) {
        for (QuestionDTO candidate : requestQuestions(
                concept, 1, teacherPrompt, context, existing, List.of())) {
            if (validator.problem(candidate, concept, existing).isEmpty()) {
                return Optional.of(candidate);
            }
        }
        return Optional.empty();
    }

    /** Pide al modelo corregir una pregunta según el motivo del rechazo. */
    Optional<QuestionDTO> repair(
            QuestionDTO question,
            ConceptInput concept,
            String reason,
            List<QuestionDTO> existing) {
        TaskCancellation.throwIfCancelled();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("motivo", reason);
        payload.put("pregunta", question);
        payload.put("concepto", conceptPayload(concept));
        payload.put("preguntasExistentes", existing.stream()
                .filter(other -> other != question)
                .map(QuestionDTO::question)
                .toList());
        List<QuestionDTO> candidates = callModel(REPAIR_PROMPT, payload, 1, concept);
        List<QuestionDTO> others = existing.stream().filter(other -> other != question).toList();
        for (QuestionDTO candidate : candidates) {
            if (validator.problem(candidate, concept, others).isEmpty()) {
                return Optional.of(candidate);
            }
        }
        return Optional.empty();
    }

    private List<QuestionDTO> requestQuestions(
            ConceptInput concept,
            int wanted,
            String teacherPrompt,
            List<ContextInput> context,
            List<QuestionDTO> existing,
            List<String> previousRejections) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("cantidad", wanted);
        payload.put("instruccionDocente", teacherPrompt);
        payload.put("concepto", conceptPayload(concept));
        payload.put("preguntasExistentes", existing.stream()
                .filter(question -> question.conceptId().equals(concept.id()))
                .map(QuestionDTO::question)
                .toList());
        payload.put("contexto", relevantContext(concept, context));
        if (!previousRejections.isEmpty()) {
            payload.put("erroresAnteriores", new ArrayList<>(new HashSet<>(previousRejections)));
        }
        return callModel(SYSTEM_PROMPT, payload, wanted, concept);
    }

    private List<QuestionDTO> callModel(
            String systemPrompt,
            Map<String, Object> payload,
            int maxQuestions,
            ConceptInput concept) {
        TaskCancellation.throwIfCancelled();
        String userPrompt;
        try {
            userPrompt = objectMapper.writeValueAsString(payload);
        } catch (JacksonException exception) {
            throw new IllegalStateException("No se pudo serializar la solicitud del quiz.", exception);
        }
        String raw;
        try {
            raw = retry.call("quiz-concepto", () ->
                    client.generateStructured(systemPrompt, userPrompt, schema(maxQuestions)));
        } catch (AiModelClient.InvalidModelResponseException
                 | AiModelClient.ModelOutputTruncatedException exception) {
            LOGGER.log(Level.WARNING,
                    "QUIZ_RESPUESTA_INVALIDA: conceptId={0}, detalle={1}",
                    new Object[]{concept.id(), exception.getMessage()});
            return List.of();
        }
        return parse(raw, concept);
    }

    private List<QuestionDTO> parse(String raw, ConceptInput concept) {
        JsonNode root;
        try {
            root = objectMapper.readTree(raw);
        } catch (JacksonException exception) {
            LOGGER.log(Level.WARNING,
                    "QUIZ_RESPUESTA_INVALIDA: conceptId={0}, json=invalido",
                    concept.id());
            return List.of();
        }
        JsonNode questions = root == null ? null : root.get("questions");
        if (questions == null || !questions.isArray()) {
            return List.of();
        }
        List<QuestionDTO> parsed = new ArrayList<>();
        for (JsonNode node : questions) {
            List<OptionDTO> options = new ArrayList<>();
            node.path("options").forEach(option -> options.add(new OptionDTO(
                    text(option, "text"),
                    option.path("isCorrect").asBoolean(false))));
            String conceptName = text(node, "conceptName");
            String conceptId = text(node, "conceptId");
            parsed.add(new QuestionDTO(
                    conceptId,
                    conceptName.isBlank() && concept.id().equals(conceptId)
                            ? concept.name()
                            : conceptName,
                    text(node, "question"),
                    text(node, "evidence"),
                    options));
        }
        return parsed;
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value != null && value.isString() ? value.asString().trim() : "";
    }

    private static Map<String, Object> conceptPayload(ConceptInput concept) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("conceptId", concept.id());
        payload.put("conceptName", concept.name());
        payload.put("unidad", concept.unidadNumero() == null
                ? concept.unidadNombre()
                : "Unidad " + concept.unidadNumero() + ": " + concept.unidadNombre());
        payload.put("tema", concept.temaNombre());
        payload.put("contenido", concept.content().stream()
                .map(ContentInput::description)
                .toList());
        return payload;
    }

    /** Solo los fragmentos de las fuentes que comparten vocabulario con el subtema. */
    static List<ContextInput> relevantContext(ConceptInput concept, List<ContextInput> context) {
        if (context == null || context.isEmpty()) {
            return List.of();
        }
        Set<String> vocabulary = new HashSet<>(QuizText.tokens(concept.name()));
        concept.content().forEach(item -> vocabulary.addAll(QuizText.tokens(item.description())));
        return context.stream()
                .map(item -> Map.entry(item, QuizText.tokens(item.text()).stream()
                        .filter(vocabulary::contains)
                        .count()))
                .filter(entry -> entry.getValue() >= 2)
                .sorted(Map.Entry.<ContextInput, Long>comparingByValue().reversed())
                .limit(MAX_CONTEXT_ITEMS)
                .map(Map.Entry::getKey)
                .toList();
    }

    private static int deficit(Slot slot, Map<Slot, List<QuestionDTO>> accepted) {
        return slot.objetivo - accepted.getOrDefault(slot, List.of()).size();
    }

    /** El faltante de un concepto agotado pasa a otros del mismo grupo con capacidad libre. */
    private static void redistribute(
            Slot exhausted,
            Map<Slot, List<QuestionDTO>> accepted,
            Map<Slot, Integer> attempts,
            List<Slot> slots) {
        int missing = deficit(exhausted, accepted);
        int moved = 0;
        // Con cantidad explícita los objetivos pueden pasar de 3: las capas llegan hasta donde haga falta.
        int maxLayer = Math.max(QuizCoveragePlanner.MAX_PER_CONCEPT,
                slots.stream().mapToInt(slot -> slot.objetivo).max().orElse(0) + missing);
        for (int layer = 1; layer <= maxLayer && missing > 0; layer++) {
            for (Slot other : slots) {
                if (missing == 0) {
                    break;
                }
                if (other != exhausted
                        && other.grupo.equals(exhausted.grupo)
                        && other.objetivo < layer
                        && other.libre() > 0
                        && attempts.getOrDefault(other, 0) < MAX_ATTEMPTS_PER_CONCEPT) {
                    other.objetivo++;
                    exhausted.objetivo--;
                    missing--;
                    moved++;
                }
            }
        }
        LOGGER.log(Level.INFO,
                "QUIZ_REDISTRIBUCION: conceptId={0}, reasignadas={1}, sinLugar={2}",
                new Object[]{exhausted.concept.id(), moved, missing});
    }

    private static List<QuestionDTO> orderByCurriculum(List<QuestionDTO> questions, QuizPlan plan) {
        Map<String, Integer> order = new LinkedHashMap<>();
        List<ConceptInput> scope = plan.spec().alcance();
        for (int i = 0; i < scope.size(); i++) {
            order.putIfAbsent(scope.get(i).id(), i);
        }
        List<QuestionDTO> sorted = new ArrayList<>(questions);
        sorted.sort(Comparator.comparingInt(question ->
                order.getOrDefault(question.conceptId(), Integer.MAX_VALUE)));
        return sorted;
    }

    private static Map<String, Object> schema(int maxQuestions) {
        Map<String, Object> option = Map.of(
                "type", "object",
                "properties", Map.of(
                        "text", Map.of("type", "string", "minLength", 1),
                        "isCorrect", Map.of("type", "boolean")),
                "required", List.of("text", "isCorrect"),
                "additionalProperties", false);
        Map<String, Object> question = Map.of(
                "type", "object",
                "properties", Map.of(
                        "conceptId", Map.of("type", "string", "minLength", 1),
                        "conceptName", Map.of("type", "string", "minLength", 1),
                        "question", Map.of("type", "string", "minLength", 1),
                        "evidence", Map.of("type", "string", "minLength", 1),
                        "options", Map.of(
                                "type", "array",
                                "items", option,
                                "minItems", 2,
                                "maxItems", 4)),
                "required", List.of("conceptId", "conceptName", "question", "evidence", "options"),
                "additionalProperties", false);
        return Map.of(
                "type", "object",
                "properties", Map.of(
                        "questions", Map.of(
                                "type", "array",
                                "items", question,
                                "minItems", 1,
                                "maxItems", Math.max(1, maxQuestions))),
                "required", List.of("questions"),
                "additionalProperties", false);
    }
}
