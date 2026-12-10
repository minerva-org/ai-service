package com.minerva.aiservice.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import org.junit.jupiter.api.Test;

import com.minerva.aiservice.dto.QuizGenerationRequest;
import com.minerva.aiservice.dto.QuizGenerationRequest.ConceptInput;
import com.minerva.aiservice.dto.QuizGenerationRequest.ContentInput;
import com.minerva.aiservice.dto.QuizGenerationResponse;
import com.minerva.aiservice.service.QuizPromptParser.Elemento;
import com.minerva.aiservice.service.QuizRequestInterpreter.QuizSpec;

import jakarta.validation.Validation;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

class QuizHarnessTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String LONG = "Contenido amplio y verificable del subtema con varios detalles. ";

    // ---------- Etapa 1: lectura determinista ----------

    @Test
    void parsesPerElementCountsAndUnits() {
        var perElement = QuizPromptParser.perElement(
                "Quiero 2 preguntas de cada tema de la unidad 1").orElseThrow();
        assertEquals(2, perElement.cantidad());
        assertEquals(Elemento.TEMA, perElement.elemento());
        assertEquals(List.of(1), QuizPromptParser.unitNumbers(
                "Quiero 2 preguntas de cada tema de la unidad 1"));
        assertEquals(15, QuizPromptParser.explicitCount("Un quiz de quince preguntas").orElseThrow());
        assertEquals(List.of(1, 2, 3), QuizPromptParser.unitNumbers("de las unidades 1 a 3"));
        assertEquals(List.of(2, 4), QuizPromptParser.unitNumbers("de la Unidad II y 4"));
        assertTrue(QuizPromptParser.explicitCount("preguntas de la unidad 3").isEmpty());
    }

    @Test
    void interpretsExplicitCountWithinUnit() {
        QuizSpec spec = interpret("Quiero un quiz con 15 preguntas de la unidad 2", "{}");
        assertEquals(15, spec.total());
        assertTrue(spec.cantidadExplicita());
        assertTrue(spec.alcance().stream().allMatch(concept -> concept.unidadNumero() == 2));
        assertEquals("Unidad 2", spec.descripcionAlcance());
    }

    @Test
    void multipliesPerElementCount() {
        QuizSpec spec = interpret("Quiero 3 preguntas de cada tema de la unidad 1", "{}");
        assertEquals(Elemento.TEMA, spec.elemento());
        assertEquals(6, spec.total()); // 3 × 2 temas de la unidad 1
    }

    @Test
    void defaultsToTenAndCapsAtThirty() {
        assertEquals(10, interpret("Hazme un quiz general", "{}").total());
        assertFalse(interpret("Hazme un quiz general", "{}").cantidadExplicita());
        QuizSpec capped = interpret("Quiero 50 preguntas", "{}");
        assertEquals(30, capped.total());
        assertTrue(capped.limiteAplicado());
        assertFalse(capped.advertencias().isEmpty());
    }

    @Test
    void ignoresCountsTheModelInvents() {
        QuizSpec spec = interpret("Hazme un quiz de repaso",
                "{\"cantidadExplicita\":12,\"cantidadPorElemento\":0,\"elemento\":\"NINGUNO\","
                        + "\"unidades\":[],\"temas\":[],\"conceptos\":[]}");
        assertEquals(10, spec.total());
    }

    @Test
    void resolvesTopicNamedByTheModel() {
        QuizSpec spec = interpret("Quiz de 4 preguntas sobre estructuras lineales",
                "{\"cantidadExplicita\":4,\"cantidadPorElemento\":0,\"elemento\":\"NINGUNO\","
                        + "\"unidades\":[],\"temas\":[\"Tema 2.1\"],\"conceptos\":[]}");
        assertEquals(4, spec.total());
        assertTrue(spec.alcance().stream().allMatch(c -> c.temaNombre().equals("Tema 2.1")));
    }

    // ---------- Etapa 2: plan ----------

    @Test
    void generalPlanCoversEveryTopicBeforeRepeating() {
        QuizSpec spec = spec(4, curriculum(LONG + LONG + LONG + LONG + LONG + LONG + LONG + LONG + LONG + LONG));
        var plan = QuizCoveragePlanner.plan(spec);
        assertEquals(4, plan.planificadas());
        assertEquals(4, plan.asignados().stream().map(slot -> slot.concept.temaKey()).distinct().count());
        assertTrue(plan.advertencias().isEmpty());
    }

    @Test
    void planWarnsWhenContentIsNotEnough() {
        List<ConceptInput> concepts = List.of(
                concept("c1", "Uno", 1, "T", "corto"),
                concept("c2", "Dos", 1, "T", null));
        var plan = QuizCoveragePlanner.plan(explicitSpec(5, concepts));
        // Pedida explícitamente: el subtema con contenido absorbe las 5 y se avisa la capacidad.
        assertEquals(5, plan.planificadas());
        assertTrue(plan.advertencias().get(0).contains("se recomiendan hasta 1 pregunta"));
    }

    @Test
    void withoutRequestedCountProducesWhatContentAllows() {
        List<ConceptInput> concepts = List.of(
                concept("c1", "Uno", 1, "T", "corto"),
                concept("c2", "Dos", 1, "T", null));
        var plan = QuizCoveragePlanner.plan(spec(10, concepts));
        assertEquals(1, plan.planificadas());
        // No es un faltante: el docente no pidió 10. Solo se informa qué quedó fuera.
        assertEquals(List.of("Se planearon 1 pregunta con el contenido disponible en todo el temario."
                + " Subtemas sin contenido: Dos."), plan.advertencias());

        var full = QuizCoveragePlanner.plan(spec(10, List.of(concept("c1", "Uno", 1, "T", "corto"))));
        assertEquals(1, full.planificadas());
        assertTrue(full.advertencias().isEmpty());
    }

    @Test
    void summaryReportsPlannedAsRequestedWhenNoCountWasGiven() {
        FakeModel model = new FakeModel();
        model.generator = payload -> questions(payload, false);
        var service = new QuizGenerationService(
                model.client(), MAPPER, Validation.buildDefaultValidatorFactory().getValidator(),
                null, ModelCallRetry.none());
        List<ConceptInput> concepts = List.of(
                concept("c1", "Uno", 1, "T1", "corto"),
                concept("c2", "Dos", 1, "T2", "corto"));

        QuizGenerationResponse response = service.generate(
                new QuizGenerationRequest("Hazme un quiz de repaso", concepts));

        assertEquals(2, response.questions().size());
        assertEquals(2, response.resumen().solicitadas());
        assertTrue(response.resumen().advertencias().isEmpty());
    }

    @Test
    void neverAssignsMoreThanThreePerConcept() {
        var plan = QuizCoveragePlanner.plan(spec(10, List.of(
                concept("c1", "Uno", 1, "T", LONG.repeat(20)))));
        assertEquals(3, plan.planificadas());
    }

    @Test
    void explicitCountIgnoresSuggestedCapPerConcept() {
        var plan = QuizCoveragePlanner.plan(explicitSpec(10, List.of(
                concept("c1", "Uno", 1, "T", LONG.repeat(20)))));
        assertEquals(10, plan.planificadas());
        // Se genera todo lo pedido, pero se avisa cuánto sostiene el contenido.
        assertEquals(List.of("Con el contenido disponible en todo el temario se recomiendan hasta 3 preguntas"
                        + " (1 subtema con contenido); se generarán 10, así que algunas pueden tratar ideas parecidas."),
                plan.advertencias());
    }

    @Test
    void explicitCountKeepsCoverageAndSkipsConceptsWithoutContent() {
        var plan = QuizCoveragePlanner.plan(explicitSpec(9, List.of(
                concept("c1", "Amplio", 1, "T1", LONG.repeat(20)),
                concept("c2", "Breve", 1, "T2", "corto"),
                concept("c3", "Vacio", 1, "T3", null))));
        assertEquals(9, plan.planificadas());
        assertEquals(1, plan.advertencias().size());
        assertTrue(plan.advertencias().get(0).contains("se recomiendan hasta 4 preguntas (2 subtemas"));
        Map<String, Integer> byId = new java.util.HashMap<>();
        plan.slots().forEach(slot -> byId.put(slot.concept.id(), slot.objetivo));
        assertEquals(0, byId.get("c3"));
        // Primero la capacidad sugerida (3 y 1); el resto se reparte parejo: 5 y 4.
        assertEquals(5, byId.get("c1"));
        assertEquals(4, byId.get("c2"));
    }

    @Test
    void explicitCountStillWarnsWhenNothingHasContent() {
        var plan = QuizCoveragePlanner.plan(explicitSpec(5, List.of(
                concept("c1", "Vacio", 1, "T", null))));
        assertEquals(0, plan.planificadas());
        assertTrue(plan.advertencias().get(0).contains("Solo hay contenido para 0 de 5"));
    }

    // ---------- Cantidades por unidad ----------

    @Test
    void parsesOneCountPerUnit() {
        var segments = QuizPromptParser.unitSegments(
                "Generame 5 preguntas de la unidad 1 y otras 5 preguntas de la unidad 2");
        assertEquals(List.of(
                new QuizPromptParser.UnitSegment(5, List.of(1)),
                new QuizPromptParser.UnitSegment(5, List.of(2))), segments);
        assertEquals(List.of(
                new QuizPromptParser.UnitSegment(4, List.of(1, 2)),
                new QuizPromptParser.UnitSegment(3, List.of(3))),
                QuizPromptParser.unitSegments("4 preguntas faciles de las unidades 1 y 2, y 3 de la unidad 3"));
        assertEquals(List.of(1, 2), QuizPromptParser.unitNumbers("5 de la unidad 1 y 5 de la unidad 2"));
        assertEquals(List.of(1, 2, 3), QuizPromptParser.unitNumbers("de las unidades 1, 2 y 3"));
        // Una sola cantidad no es reparto por unidad; "un" es artículo.
        assertTrue(QuizPromptParser.unitSegments("15 preguntas de la unidad 2").isEmpty());
        assertTrue(QuizPromptParser.unitSegments(
                "Haz un quiz de la unidad 1 y 5 preguntas de la unidad 2").isEmpty());
    }

    @Test
    void sumsCountsPerUnitAndWarnsWhenContentIsThin() {
        List<ConceptInput> concepts = List.of(
                concept("c1", "Uno", 1, "T1", LONG.repeat(20)),
                concept("c2", "Dos", 1, "T2", LONG.repeat(20)),
                concept("c3", "Tres", 1, "T3", null),
                concept("c4", "Cuatro", 2, "T4", LONG.repeat(20)),
                concept("c5", "Cinco", 2, "T5", null));
        QuizSpec spec = interpret(
                "Generame 5 preguntas de la unidad 1 y otras 5 preguntas de la unidad 2", "{}", concepts);

        assertEquals(10, spec.total());
        assertTrue(spec.cantidadExplicita());
        assertEquals(2, spec.cuotas().size());

        var plan = QuizCoveragePlanner.plan(spec);
        assertEquals(10, plan.planificadas());
        Map<String, Integer> byId = new java.util.HashMap<>();
        plan.slots().forEach(slot -> byId.put(slot.concept.id(), slot.objetivo));
        assertEquals(5, byId.get("c1") + byId.get("c2"));
        assertEquals(5, byId.get("c4"));
        assertEquals(0, byId.get("c3") + byId.get("c5"));
        // Unidad 1 sostiene 6 (2 subtemas × 3): sin aviso. Unidad 2 solo 3: aviso con la cifra.
        assertEquals(1, plan.advertencias().size());
        assertTrue(plan.advertencias().get(0).startsWith(
                "Con el contenido disponible en la Unidad 2 se recomiendan hasta 3 preguntas (1 subtema"));
    }

    @Test
    void quizForSeveralUnitsSplitsTheTotalEvenly() {
        List<ConceptInput> concepts = new ArrayList<>();
        for (int i = 1; i <= 12; i++) {
            concepts.add(concept("u1c" + i, "U1 subtema " + i, 1, "T1-" + (i % 3), LONG.repeat(20)));
        }
        for (int i = 1; i <= 6; i++) {
            concepts.add(concept("u2c" + i, "U2 subtema " + i, 2, "T2-" + (i % 2), LONG.repeat(20)));
        }
        concepts.add(concept("u3c1", "U3 subtema", 3, "T3", LONG.repeat(20)));
        QuizSpec spec = interpret("Generame un quiz para la unidad 1 y 2", "{}", concepts);

        assertEquals(10, spec.total());
        assertEquals(2, spec.cuotas().size());
        var plan = QuizCoveragePlanner.plan(spec);
        Map<Integer, Integer> byUnit = new java.util.TreeMap<>();
        plan.slots().forEach(slot -> byUnit.merge(slot.concept.unidadNumero(), slot.objetivo, Integer::sum));
        assertEquals(5, byUnit.get(1));
        assertEquals(5, byUnit.get(2));
        assertEquals(0, byUnit.getOrDefault(3, 0));
        assertTrue(plan.advertencias().isEmpty());
    }

    @Test
    void quizForSeveralUnitsWarnsWhenOneHasNoContent() {
        List<ConceptInput> concepts = new ArrayList<>();
        for (int i = 1; i <= 12; i++) {
            concepts.add(concept("u1c" + i, "U1 subtema " + i, 1, "T1-" + (i % 3), LONG.repeat(20)));
        }
        for (int i = 1; i <= 3; i++) {
            concepts.add(concept("u2c" + i, "U2 subtema " + i, 2, "T2", null));
        }
        QuizSpec spec = interpret("Generame un quiz para la unidad 1 y 2", "{}", concepts);
        var plan = QuizCoveragePlanner.plan(spec);

        Map<Integer, Integer> byUnit = new java.util.TreeMap<>();
        plan.slots().forEach(slot -> byUnit.merge(slot.concept.unidadNumero(), slot.objetivo, Integer::sum));
        assertEquals(5, byUnit.get(1));
        assertEquals(0, byUnit.getOrDefault(2, 0));
        assertEquals(1, plan.advertencias().size());
        String aviso = plan.advertencias().get(0);
        assertTrue(aviso.contains("Unidad 2"), aviso);
        assertTrue(aviso.contains("U2 subtema 1"), aviso);
    }

    @Test
    void severalUnitsSplitAlsoAppliesToExplicitCounts() {
        QuizSpec spec = interpret("Quiz de 9 preguntas de las unidades 1, 2 y 3", "{}",
                List.of(concept("a", "A", 1, "T1", LONG.repeat(20)),
                        concept("b", "B", 2, "T2", LONG.repeat(20)),
                        concept("c", "C", 3, "T3", LONG.repeat(20))));
        assertEquals(List.of(3, 3, 3), spec.cuotas().stream().map(cuota -> cuota.cantidad()).toList());
    }

    @Test
    void breakdownWinsOverMismatchedTotalAndWarns() {
        QuizSpec spec = interpret(
                "Quiz de 15 preguntas: 5 de la unidad 1 y 5 de la unidad 2", "{}");
        assertEquals(10, spec.total());
        assertTrue(spec.advertencias().contains(
                "Pediste 15 preguntas, pero el reparto por unidad suma 10; se respeta el reparto."));

        QuizSpec over = interpret(
                "10 preguntas en total, 8 de la unidad 1 y 5 de la unidad 2", "{}");
        assertEquals(13, over.total());
        assertTrue(over.advertencias().stream().anyMatch(w -> w.startsWith("Pediste 10 preguntas")));

        QuizSpec matching = interpret(
                "Quiz de 10 preguntas: 5 de la unidad 1 y 5 de la unidad 2", "{}");
        assertEquals(10, matching.total());
        assertEquals(List.of(), matching.advertencias());
    }

    @Test
    void scalesCountsPerUnitToTheMaximum() {
        QuizSpec spec = interpret("20 preguntas de la unidad 1 y 20 preguntas de la unidad 2", "{}");
        assertEquals(30, spec.total());
        assertTrue(spec.limiteAplicado());
        assertEquals(List.of(15, 15), spec.cuotas().stream().map(QuizRequestInterpreter.Cuota::cantidad).toList());
    }

    @Test
    void warnsWithAvailableCountWhenOneUnitHasNoContent() {
        List<ConceptInput> concepts = List.of(
                concept("c1", "Uno", 1, "T1", LONG.repeat(20)),
                concept("c2", "Dos", 2, "T2", null));
        var plan = QuizCoveragePlanner.plan(interpret(
                "5 preguntas de la unidad 1 y 5 preguntas de la unidad 2", "{}", concepts));
        assertEquals(5, plan.planificadas());
        assertTrue(plan.advertencias().stream().anyMatch(warning ->
                warning.startsWith("Solo hay contenido para 0 de 5 preguntas en la Unidad 2")));
    }

    // ---------- Etapas 3 y 4: servicio completo ----------

    @Test
    void rejectsOutOfScopePromptBeforeGenerating() {
        FakeModel model = new FakeModel();
        AtomicInteger generatorCalls = new AtomicInteger();
        List<String> guardInputs = new ArrayList<>();
        model.guard = userPrompt -> {
            guardInputs.add(userPrompt);
            return "{\"enAlcance\":false,\"motivo\":\"OTRA_TAREA\",\"explicacion\":\"pide una receta\"}";
        };
        model.generator = payload -> {
            generatorCalls.incrementAndGet();
            return questions(payload, false);
        };
        var service = new QuizGenerationService(
                model.client(), MAPPER, Validation.buildDefaultValidatorFactory().getValidator(),
                null, ModelCallRetry.none());

        var error = assertThrows(PromptScopeGuard.PromptOutOfScopeException.class, () -> service.generate(
                new QuizGenerationRequest("Crea una receta sobre cómo elaborar huevos fritos", curriculum(LONG))));

        assertEquals(PromptScopeGuard.Motivo.OTRA_TAREA, error.motivo());
        assertTrue(error.getMessage().startsWith("Esa solicitud no corresponde"));
        assertTrue(error.getMessage().contains("preguntas de opción múltiple"));
        assertEquals(0, generatorCalls.get());
        assertTrue(guardInputs.get(0).contains("Temario del grupo"));
        assertEquals(UserFacingErrors.message(error), error.getMessage());
    }

    @Test
    void refillsRejectedQuestionsUntilPlanIsMet() {
        FakeModel model = new FakeModel();
        AtomicInteger calls = new AtomicInteger();
        model.generator = payload -> {
            // Primera llamada: dos correctas (inválida). Después, válidas.
            boolean invalid = calls.getAndIncrement() == 0;
            return questions(payload, invalid);
        };
        var service = new QuizGenerationService(
                model.client(), MAPPER, Validation.buildDefaultValidatorFactory().getValidator(),
                null, ModelCallRetry.none());
        List<QuizProgress> progress = new ArrayList<>();

        QuizGenerationResponse response = service.generate(
                new QuizGenerationRequest("Quiz de 4 preguntas", curriculum(LONG)), progress::add);

        assertEquals(4, response.questions().size());
        assertEquals(4, response.resumen().generadas());
        assertTrue(progress.stream().anyMatch(p -> p.etapa() == QuizProgress.Etapa.GENERANDO
                && p.mensaje().startsWith("Pregunta 4/4")));
        assertTrue(progress.stream().anyMatch(p -> p.etapa() == QuizProgress.Etapa.PLANIFICANDO));
    }

    @Test
    void rejectsDuplicatedQuestions() {
        FakeModel model = new FakeModel();
        model.generator = payload -> {
            JsonNode concept = payload.get("concepto");
            String id = concept.get("conceptId").asString();
            String name = concept.get("conceptName").asString();
            String evidence = concept.get("contenido").get(0).asString();
            int existing = payload.get("preguntasExistentes").size();
            // Siempre la misma pregunta hasta que ya existe; luego una distinta.
            String stem = existing == 0 ? "¿Qué describe " + name + "?" : "¿Cuál es el uso principal de " + name + "?";
            return "{\"questions\":[" + question(id, name, stem, evidence, false) + ","
                    + question(id, name, "¿Qué describe " + name + "?", evidence, false) + "]}";
        };
        var service = new QuizGenerationService(
                model.client(), MAPPER, Validation.buildDefaultValidatorFactory().getValidator(),
                null, ModelCallRetry.none());

        QuizGenerationResponse response = service.generate(new QuizGenerationRequest(
                "Quiz de 2 preguntas",
                List.of(concept("c1", "Pilas", 1, "Lineales", LONG + LONG))));

        assertEquals(2, response.questions().size());
        assertFalse(response.questions().get(0).question()
                .equals(response.questions().get(1).question()));
    }

    @Test
    void judgeTriggersCorrectionFallback() {
        FakeModel model = new FakeModel();
        model.generator = payload -> questions(payload, false);
        AtomicInteger judgeCalls = new AtomicInteger();
        model.judge = payload -> judgeCalls.getAndIncrement() == 0
                ? "{\"revisiones\":[{\"indice\":1,\"valida\":false,\"motivo\":\"la respuesta es ambigua\"}]}"
                : "{\"revisiones\":[]}";
        model.repair = payload -> {
            JsonNode concept = payload.get("concepto");
            return "{\"questions\":[" + question(
                    concept.get("conceptId").asString(),
                    concept.get("conceptName").asString(),
                    "Pregunta corregida sin ambigüedad",
                    concept.get("contenido").get(0).asString(), false) + "]}";
        };
        var service = new QuizGenerationService(
                model.client(), MAPPER, Validation.buildDefaultValidatorFactory().getValidator(),
                model.client(), ModelCallRetry.none());
        List<QuizProgress> progress = new ArrayList<>();

        QuizGenerationResponse response = service.generate(new QuizGenerationRequest(
                "Quiz de 2 preguntas",
                List.of(concept("c1", "Pilas", 1, "Lineales", LONG + LONG))), progress::add);

        assertEquals(2, response.questions().size());
        assertTrue(response.questions().stream()
                .anyMatch(q -> q.question().equals("Pregunta corregida sin ambigüedad")));
        assertTrue(progress.stream().anyMatch(p -> p.etapa() == QuizProgress.Etapa.CORRIGIENDO));
    }

    @Test
    void failsWithClearMessageWhenScopeHasNoContent() {
        FakeModel model = new FakeModel();
        var service = new QuizGenerationService(
                model.client(), MAPPER, Validation.buildDefaultValidatorFactory().getValidator(),
                null, ModelCallRetry.none());
        var exception = assertThrows(
                QuizGenerationService.InsufficientQuizContentException.class,
                () -> service.generate(new QuizGenerationRequest(
                        "Quiz", List.of(concept("c1", "Vacío", 1, "T", null)))));
        assertEquals(exception.getMessage(), UserFacingErrors.message(exception));
    }

    // ---------- utilidades ----------

    private static QuizSpec interpret(String prompt, String modelAnswer) {
        return interpret(prompt, modelAnswer, curriculum(LONG));
    }

    private static QuizSpec interpret(String prompt, String modelAnswer, List<ConceptInput> concepts) {
        FakeModel model = new FakeModel();
        model.interpreter = ignored -> modelAnswer;
        return new QuizRequestInterpreter(model.client(), MAPPER, ModelCallRetry.none())
                .interpret(new QuizGenerationRequest(prompt, concepts));
    }

    private static QuizSpec explicitSpec(int total, List<ConceptInput> scope) {
        return new QuizSpec(total, total, false, Elemento.NINGUNO, null,
                scope, "todo el temario", List.of(), true);
    }

    private static QuizSpec spec(int total, List<ConceptInput> scope) {
        return new QuizSpec(total, total, false, Elemento.NINGUNO, null,
                scope, "todo el temario", List.of());
    }

    /** 2 unidades × 2 temas × 2 subtemas. */
    private static List<ConceptInput> curriculum(String content) {
        List<ConceptInput> concepts = new ArrayList<>();
        for (int unit = 1; unit <= 2; unit++) {
            for (int topic = 1; topic <= 2; topic++) {
                for (int c = 1; c <= 2; c++) {
                    concepts.add(concept("c" + unit + topic + c,
                            "Subtema " + unit + "." + topic + "." + c,
                            unit, "Tema " + unit + "." + topic,
                            content + " (" + unit + topic + c + ")"));
                }
            }
        }
        return concepts;
    }

    private static ConceptInput concept(String id, String name, int unit, String topic, String content) {
        return new ConceptInput(id, name,
                content == null ? List.of() : List.of(new ContentInput(content)),
                "t-" + unit + "-" + topic, topic, 1,
                "u-" + unit, "Unidad " + unit, unit);
    }

    private static final AtomicInteger STEM = new AtomicInteger();

    private static String questions(JsonNode payload, boolean invalid) {
        JsonNode concept = payload.get("concepto");
        String id = concept.get("conceptId").asString();
        String name = concept.get("conceptName").asString();
        String evidence = concept.get("contenido").get(0).asString();
        int wanted = payload.get("cantidad").asInt();
        List<String> items = new ArrayList<>();
        for (int i = 0; i < wanted; i++) {
            items.add(question(id, name,
                    "Pregunta item" + STEM.incrementAndGet() + " acerca de " + name,
                    evidence, invalid));
        }
        return "{\"questions\":[" + String.join(",", items) + "]}";
    }

    private static String question(String id, String name, String stem, String evidence, boolean twoCorrect) {
        return MAPPER.writeValueAsString(Map.of(
                "conceptId", id,
                "conceptName", name,
                "question", stem,
                "evidence", evidence,
                "options", List.of(
                        Map.of("text", "Correcta", "isCorrect", true),
                        Map.of("text", "Distractor", "isCorrect", twoCorrect))));
    }

    /** Modelo falso que responde según la etapa, reconocida por su prompt de sistema. */
    private static final class FakeModel {
        Function<JsonNode, String> interpreter = ignored -> "{}";
        Function<JsonNode, String> generator = ignored -> "{\"questions\":[]}";
        Function<JsonNode, String> repair = ignored -> "{\"questions\":[]}";
        Function<JsonNode, String> judge = ignored -> "{\"revisiones\":[]}";
        Function<String, String> guard = ignored ->
                "{\"enAlcance\":true,\"motivo\":\"SOLICITUD_VALIDA\",\"explicacion\":\"\"}";

        AiModelClient client() {
            return new AiModelClient() {
                @Override
                public String provider() {
                    return "fake";
                }

                @Override
                public String model() {
                    return "fake";
                }

                @Override
                public boolean isConfiguredModelAvailable() {
                    return true;
                }

                @Override
                public <T> T generateJson(String systemPrompt, String userPrompt, Class<T> responseType) {
                    throw new UnsupportedOperationException();
                }

                @Override
                public String generateStructured(String systemPrompt, String userPrompt, Map<String, Object> schema) {
                    if (systemPrompt.contains("filtro de entrada")) {
                        return guard.apply(userPrompt);
                    }
                    if (systemPrompt.contains("extraes su intención")) {
                        return interpreter.apply(null);
                    }
                    JsonNode payload = MAPPER.readTree(userPrompt);
                    if (systemPrompt.contains("Revisas preguntas")) {
                        return judge.apply(payload);
                    }
                    if (systemPrompt.contains("Corriges una pregunta")) {
                        return repair.apply(payload);
                    }
                    return generator.apply(payload);
                }
            };
        }
    }
}
