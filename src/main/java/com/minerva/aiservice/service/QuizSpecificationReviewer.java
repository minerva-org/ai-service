package com.minerva.aiservice.service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.stream.Collectors;

import com.minerva.aiservice.dto.QuizGenerationRequest.ConceptInput;
import com.minerva.aiservice.dto.QuizGenerationRequest.ContentInput;
import com.minerva.aiservice.dto.QuizGenerationRequest.ContextInput;
import com.minerva.aiservice.dto.QuizGenerationResponse.OptionDTO;
import com.minerva.aiservice.dto.QuizGenerationResponse.QuestionDTO;
import com.minerva.aiservice.service.QuizCoveragePlanner.QuizPlan;
import com.minerva.aiservice.service.QuizIterativeGenerator.ProgressSink;
import com.minerva.aiservice.service.QuizProgress.Etapa;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Etapa 4: comprueba que el quiz cumpla la especificación y corrige lo que no.
 * Primero reglas deterministas; después, si hay juez, que la respuesta marcada
 * se sostenga con el contenido. Cada falla se intenta corregir hasta
 * {@link #MAX_CORRECTION_ROUNDS} veces; lo irreparable se reemplaza o se avisa.
 */
final class QuizSpecificationReviewer {
    static final int MAX_CORRECTION_ROUNDS = 2;
    private static final int JUDGE_BATCH = 10;
    private static final int MAX_CONTENT_CHARS = 1_200;

    private static final Logger LOGGER =
            Logger.getLogger(QuizSpecificationReviewer.class.getName());

    private static final String JUDGE_PROMPT = """
            ## Rol
            Revisas preguntas de un quiz contra el contenido de su subtema.

            ## Reglas
            - Para cada pregunta decide si es válida:
              * la respuesta marcada es correcta según el "contenido";
              * ninguna otra opción también es correcta;
              * la pregunta es clara y no ambigua.
            - Si es válida: "valida": true y "motivo": "".
            - Si no: "valida": false y en "motivo" explica el problema en una frase.
            - Devuelve una revisión por cada "indice" recibido.
            - Devuelve exclusivamente JSON conforme al esquema.
            """;

    record Review(List<QuestionDTO> questions, List<String> advertencias) {
    }

    private final AiModelClient judge;
    private final ObjectMapper objectMapper;
    private final ModelCallRetry retry;
    private final QuizQuestionValidator validator;
    private final QuizIterativeGenerator generator;

    /** {@code judge} puede ser nulo: entonces solo se aplican las reglas deterministas. */
    QuizSpecificationReviewer(
            AiModelClient judge,
            ObjectMapper objectMapper,
            ModelCallRetry retry,
            QuizQuestionValidator validator,
            QuizIterativeGenerator generator) {
        this.judge = judge;
        this.objectMapper = objectMapper;
        this.retry = retry;
        this.validator = validator;
        this.generator = generator;
    }

    Review review(
            List<QuestionDTO> generated,
            QuizPlan plan,
            String teacherPrompt,
            List<ContextInput> context,
            ProgressSink sink) {
        Map<String, ConceptInput> concepts = new LinkedHashMap<>();
        plan.spec().alcance().forEach(concept -> concepts.putIfAbsent(concept.id(), concept));
        List<QuestionDTO> questions = new ArrayList<>(generated);
        List<String> warnings = new ArrayList<>();
        int total = questions.size();

        sink.report(Etapa.VALIDANDO,
                "Verificando que el quiz cumpla la especificación", 0, total);
        Map<QuestionDTO, String> failures = new LinkedHashMap<>(deterministicProblems(questions, concepts));
        failures.putAll(judge(questions, concepts, sink, total));

        for (int round = 1; round <= MAX_CORRECTION_ROUNDS && !failures.isEmpty(); round++) {
            Map<QuestionDTO, String> pending = new LinkedHashMap<>();
            List<QuestionDTO> fixedNow = new ArrayList<>();
            int index = 0;
            for (Map.Entry<QuestionDTO, String> failure : failures.entrySet()) {
                TaskCancellation.throwIfCancelled();
                QuestionDTO question = failure.getKey();
                ConceptInput concept = concepts.get(question.conceptId());
                index++;
                sink.report(Etapa.CORRIGIENDO,
                        "Corrigiendo pregunta " + index + "/" + failures.size()
                                + (concept == null ? "" : " · " + concept.ubicacion())
                                + ": " + failure.getValue(),
                        index, failures.size());
                Optional<QuestionDTO> fixed = concept == null
                        ? Optional.empty()
                        : generator.repair(question, concept, failure.getValue(), questions);
                int position = questions.indexOf(question);
                if (fixed.isPresent() && position >= 0) {
                    questions.set(position, fixed.get());
                    fixedNow.add(fixed.get());
                } else {
                    pending.put(question, failure.getValue());
                }
            }
            // Lo corregido vuelve al juez; lo que siga mal pasa a la siguiente ronda.
            pending.putAll(judge(fixedNow, concepts, sink, total));
            failures = pending;
        }
        List<QuestionDTO> dropped = failures.keySet().stream()
                .filter(questions::contains)
                .toList();

        // Lo irreparable se descarta y se intenta reponer con una pregunta nueva del mismo subtema.
        Map<String, Integer> lost = new LinkedHashMap<>();
        for (QuestionDTO question : dropped) {
            questions.remove(question);
            ConceptInput concept = concepts.get(question.conceptId());
            Optional<QuestionDTO> replacement = concept == null
                    ? Optional.empty()
                    : generator.generateOne(concept, teacherPrompt, context, questions);
            if (replacement.isPresent()) {
                questions.add(replacement.get());
            } else {
                lost.merge(concept == null ? question.conceptName() : concept.name(), 1, Integer::sum);
            }
        }
        lost.forEach((name, count) -> warnings.add("Se descart" + (count == 1 ? "ó " : "aron ")
                + count + (count == 1 ? " pregunta" : " preguntas") + " de «" + name
                + "» por no superar la revisión."));
        LOGGER.log(Level.INFO,
                "QUIZ_REVISION: revisadas={0}, descartadas={1}, perdidas={2}",
                new Object[]{total, dropped.size(),
                        lost.values().stream().mapToInt(Integer::intValue).sum()});
        return new Review(questions, warnings);
    }

    private Map<QuestionDTO, String> deterministicProblems(
            List<QuestionDTO> questions,
            Map<String, ConceptInput> concepts) {
        Map<QuestionDTO, String> problems = new LinkedHashMap<>();
        List<QuestionDTO> seen = new ArrayList<>();
        for (QuestionDTO question : questions) {
            ConceptInput concept = concepts.get(question.conceptId());
            if (concept == null) {
                problems.put(question, "el subtema está fuera del alcance solicitado");
                continue;
            }
            validator.problem(question, concept, seen)
                    .ifPresent(problem -> problems.put(question, problem));
            seen.add(question);
        }
        return problems;
    }

    /** Preguntas que el juez considera inválidas, con su motivo. Sin juez, ninguna. */
    private Map<QuestionDTO, String> judge(
            List<QuestionDTO> questions,
            Map<String, ConceptInput> concepts,
            ProgressSink sink,
            int total) {
        Map<QuestionDTO, String> invalid = new LinkedHashMap<>();
        if (judge == null || questions.isEmpty()) {
            return invalid;
        }
        for (int start = 0; start < questions.size(); start += JUDGE_BATCH) {
            TaskCancellation.throwIfCancelled();
            List<QuestionDTO> batch = questions.subList(
                    start, Math.min(questions.size(), start + JUDGE_BATCH));
            sink.report(Etapa.VALIDANDO,
                    "Revisando respuestas " + (start + 1) + "–" + (start + batch.size())
                            + " de " + questions.size(),
                    start + batch.size(), total);
            try {
                String raw = retry.call("quiz-juez", () -> judge.generateStructured(
                        JUDGE_PROMPT, judgePayload(batch, concepts), judgeSchema()));
                JsonNode reviews = objectMapper.readTree(raw).path("revisiones");
                for (JsonNode review : reviews) {
                    int index = review.path("indice").asInt(-1);
                    if (index >= 1 && index <= batch.size()
                            && review.path("valida").isBoolean()
                            && !review.path("valida").asBoolean()) {
                        JsonNode motivo = review.get("motivo");
                        invalid.put(batch.get(index - 1),
                                motivo != null && motivo.isString() && !motivo.asString().isBlank()
                                        ? motivo.asString().trim()
                                        : "la respuesta marcada no se sostiene con el contenido");
                    }
                }
            } catch (CancellationException exception) {
                throw exception;
            } catch (RuntimeException exception) {
                if (Thread.currentThread().isInterrupted()) {
                    throw new CancellationException("Generación cancelada.");
                }
                // El juez es una capa extra: si falla, se conserva lo que ya pasó las reglas.
                LOGGER.log(Level.WARNING,
                        "QUIZ_JUEZ_NO_DISPONIBLE: tipoError={0}, detalle={1}",
                        new Object[]{exception.getClass().getSimpleName(), exception.getMessage()});
            }
        }
        return invalid;
    }

    private String judgePayload(List<QuestionDTO> batch, Map<String, ConceptInput> concepts) {
        List<Map<String, Object>> items = new ArrayList<>();
        for (int i = 0; i < batch.size(); i++) {
            QuestionDTO question = batch.get(i);
            ConceptInput concept = concepts.get(question.conceptId());
            String content = concept == null ? "" : concept.content().stream()
                    .map(ContentInput::description)
                    .collect(Collectors.joining("\n"));
            if (content.length() > MAX_CONTENT_CHARS) {
                content = content.substring(0, MAX_CONTENT_CHARS);
            }
            List<Map<String, Object>> options = new ArrayList<>();
            String marked = "";
            for (int o = 0; o < question.options().size(); o++) {
                OptionDTO option = question.options().get(o);
                String letter = String.valueOf((char) ('A' + o));
                options.add(Map.of("letra", letter, "texto", option.text()));
                if (option.isCorrect()) {
                    marked = letter;
                }
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("indice", i + 1);
            item.put("subtema", question.conceptName());
            item.put("contenido", content);
            item.put("pregunta", question.question());
            item.put("opciones", options);
            item.put("respuestaMarcada", marked);
            items.add(item);
        }
        try {
            return objectMapper.writeValueAsString(Map.of("preguntas", items));
        } catch (JacksonException exception) {
            throw new IllegalStateException("No se pudo serializar la revisión del quiz.", exception);
        }
    }

    private static Map<String, Object> judgeSchema() {
        Map<String, Object> review = Map.of(
                "type", "object",
                "properties", Map.of(
                        "indice", Map.of("type", "integer", "minimum", 1),
                        "valida", Map.of("type", "boolean"),
                        "motivo", Map.of("type", "string")),
                "required", List.of("indice", "valida", "motivo"),
                "additionalProperties", false);
        return Map.of(
                "type", "object",
                "properties", Map.of(
                        "revisiones", Map.of("type", "array", "items", review)),
                "required", List.of("revisiones"),
                "additionalProperties", false);
    }
}
