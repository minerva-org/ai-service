package com.minerva.aiservice.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CopyOnWriteArrayList;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.minerva.aiservice.dto.CurriculumGenerationRequest;
import com.minerva.aiservice.dto.CurriculumGenerationRequest.CorrelacionRag;
import com.minerva.aiservice.dto.CurriculumGenerationResponse;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

class CurriculumGenerationServiceTest {
    private static final String DEFINITION =
            "Scrum es un marco de trabajo liviano que ayuda a generar valor.";
    private static final List<CorrelacionRag> SCRUM_CANDIDATE =
            List.of(candidate("C1", "DOC-1", 4, DEFINITION));

    private AiModelClient client;
    private ObjectMapper mapper;
    private CurriculumGenerationService service;

    @BeforeEach
    void setUp() {
        client = mock(AiModelClient.class);
        when(client.provider()).thenReturn("test");
        when(client.model()).thenReturn("modelo-prueba");
        mapper = new ObjectMapper();
        service = new CurriculumGenerationService(client, mapper);
    }

    @Test
    void addsVerifiedDefinitionFromChosenCandidate() throws Exception {
        modelReplies(reply("definicion", 1, DEFINITION));

        CurriculumGenerationResponse response = generate(tree(1), SCRUM_CANDIDATE);

        JsonNode concept = concept(response, 0);
        assertEquals("con_contenido", concept.path("estadoConcepto").asString());
        assertEquals(DEFINITION, descriptionOf(concept, 0));
        assertTrue(response.errores().isEmpty());
        assertEquals("DOC-1", response.fuentesProcesadas().getFirst().documentoId());
    }

    @Test
    void choosesTheCandidateIndicatedByTheModel() throws Exception {
        List<CorrelacionRag> candidates = new ArrayList<>();
        for (int index = 1; index <= 5; index++) {
            candidates.add(candidate("C1", "DOC-" + index, index,
                    index == 3 ? DEFINITION : "Texto relacionado numero " + index
                            + " sin definicion alguna del concepto buscado."));
        }
        modelReplies(reply("definicion", 3, DEFINITION));

        CurriculumGenerationResponse response = generate(tree(1), candidates);

        assertEquals(1, response.fuentesProcesadas().size());
        assertEquals("DOC-3", response.fuentesProcesadas().getFirst().documentoId());
    }

    @Test
    void rejectsWhenModelFindsNothingInSources() throws Exception {
        modelReplies(reply("ninguna", 0, ""));

        CurriculumGenerationResponse response = generate(tree(1), SCRUM_CANDIDATE);

        assertEquals("SIN_INFORMACION_RELEVANTE", response.errores().getFirst().codigo());
        assertTrue(response.fuentesProcesadas().isEmpty());
        assertEquals(0, concept(response, 0).path("contenido").size());
    }

    @Test
    void discardsQuoteThatIsNotInTheSource() throws Exception {
        modelReplies(reply("definicion", 1,
                "Scrum es la metodología más usada del mundo entero."));

        CurriculumGenerationResponse response = generate(tree(1), SCRUM_CANDIDATE);

        verify(client, times(CurriculumConceptJudge.MAX_ATTEMPTS))
                .generateStructured(anyString(), anyString(), anyMap());
        assertEquals(0, concept(response, 0).path("contenido").size());
        assertFalse(response.errores().isEmpty());
    }

    @Test
    void recoversWhenSecondAttemptQuotesTheSourceLiterally() throws Exception {
        modelReplies(
                reply("definicion", 1, "Texto inventado que no esta en la fuente."),
                reply("definicion", 1, DEFINITION));

        CurriculumGenerationResponse response = generate(tree(1), SCRUM_CANDIDATE);

        assertEquals(DEFINITION, descriptionOf(concept(response, 0), 0));
    }

    @Test
    void rejectsQuestionsAndInstructions() throws Exception {
        String question = "Sugiera una metrica de fiabilidad para el sistema ferroviario.";
        modelReplies(reply("informacion_relevante", 1, question));

        CurriculumGenerationResponse response = generate(tree(1),
                List.of(candidate("C1", "DOC-1", 4, question)));

        assertEquals(0, concept(response, 0).path("contenido").size());
    }

    @Test
    void doesNotDuplicateAnExistingDescription() throws Exception {
        JsonNode tree = mapper.readTree("""
                {"id":"M","tipo":"materia","nombre":"M","hijos":[
                  {"id":"U","tipo":"unidad","nombre":"U","hijos":[
                    {"id":"T","tipo":"tema","nombre":"T","hijos":[
                      {"id":"C1","tipo":"concepto","nombre":"Scrum",
                       "contenido":[{"id":"CT-1","descripcion":"%s","origen":"materia"}],
                       "hijos":[]}]}]}]}
                """.formatted(DEFINITION));
        modelReplies(reply("definicion", 1, DEFINITION));

        CurriculumGenerationResponse response = generate(tree, SCRUM_CANDIDATE);

        assertEquals(1, concept(response, 0).path("contenido").size());
    }

    @Test
    void reportsConceptsWithoutCandidatesAsNoInformation() throws Exception {
        CurriculumGenerationResponse response = generate(tree(2), List.of());

        assertEquals("SIN_INFORMACION_RELEVANTE", response.errores().getFirst().codigo());
        verify(client, times(0)).generateStructured(anyString(), anyString(), anyMap());
    }

    @Test
    void handlesTreeWithoutConcepts() throws Exception {
        JsonNode tree = mapper.readTree(
                "{\"id\":\"M\",\"tipo\":\"materia\",\"nombre\":\"M\",\"hijos\":[]}");

        CurriculumGenerationResponse response = generate(tree, List.of());

        assertEquals("SIN_INFORMACION_RELEVANTE", response.errores().getFirst().codigo());
    }

    @Test
    void rejectsInvalidTree() throws Exception {
        JsonNode invalid = mapper.readTree("{\"id\":\"M\",\"hijos\":[]}");

        assertThrows(CurriculumGenerationService.InvalidCurriculumTreeException.class,
                () -> generate(invalid, List.of()));
    }

    @Test
    void propagatesProviderFailureWhenEveryConceptFails() throws Exception {
        when(client.generateStructured(anyString(), anyString(), anyMap()))
                .thenThrow(new AiModelClient.ProviderUnavailableException(
                        "caido", new RuntimeException("timeout")));

        assertThrows(AiModelClient.ProviderUnavailableException.class,
                () -> generate(tree(2), candidatesFor(2)));
    }

    @Test
    void keepsSuccessfulConceptsWhenOnlySomeFail() throws Exception {
        when(client.generateStructured(anyString(), anyString(), anyMap()))
                .thenAnswer(invocation -> {
                    String prompt = invocation.getArgument(1);
                    if (prompt.contains("Concepto: Concepto 2")) {
                        throw new AiModelClient.ProviderUnavailableException(
                                "caido", new RuntimeException("x"));
                    }
                    return reply("definicion", 1, sentence(1));
                });

        CurriculumGenerationResponse response = generate(tree(2), candidatesFor(2));

        assertEquals(1, concept(response, 0).path("contenido").size());
        assertEquals(0, concept(response, 1).path("contenido").size());
        assertEquals("CONCEPTOS_NO_REVISADOS", response.errores().getFirst().codigo());
        assertTrue(response.errores().getFirst().mensaje().contains("1 concepto"));
    }

    @Test
    void handlesLargeTreesKeepingOrderAndProgress() throws Exception {
        int total = 120;
        when(client.generateStructured(anyString(), anyString(), anyMap()))
                .thenAnswer(invocation -> {
                    String prompt = invocation.getArgument(1);
                    int start = prompt.indexOf("Concepto: Concepto ") + 19;
                    int number = Integer.parseInt(
                            prompt.substring(start, prompt.indexOf('\n', start)).trim());
                    return reply("definicion", 1, sentence(number));
                });
        List<String> messages = new CopyOnWriteArrayList<>();

        CurriculumGenerationResponse response = service.generate(
                request(tree(total), candidatesFor(total)), messages::add);

        for (int index = 0; index < total; index++) {
            assertEquals(sentence(index + 1), descriptionOf(concept(response, index), 0));
        }
        assertEquals(total, messages.size());
        assertTrue(messages.stream().anyMatch(
                message -> message.contains("[Concepto 120] 120/120")));
    }

    @Test
    void stopsWhenTheTaskIsCancelled() throws Exception {
        when(client.generateStructured(anyString(), anyString(), anyMap()))
                .thenAnswer(invocation -> {
                    Thread.sleep(5_000);
                    return reply("ninguna", 0, "");
                });
        Thread.currentThread().interrupt();

        try {
            assertThrows(CancellationException.class,
                    () -> generate(tree(3), candidatesFor(3)));
        } finally {
            Thread.interrupted();
        }
    }

    // Input: concepto con una definición previa y un candidato que aporta información distinta.
    // Resultado esperado: se agrega el contenido nuevo y se conserva el existente.
    @Test
    void appendsDifferentContentToAConceptThatAlreadyHasSome() throws Exception {
        String complement = "Scrum organiza el trabajo en sprints de duración fija.";
        var tree = (tools.jackson.databind.node.ObjectNode) tree(1);
        var existing = (tools.jackson.databind.node.ObjectNode) tree.at("/hijos/0/hijos/0/hijos/0");
        existing.putArray("contenido").addObject()
                .put("id", "K1").put("descripcion", DEFINITION);
        modelReplies(reply("informacion_relevante", 1, complement));

        CurriculumGenerationResponse response = generate(tree,
                List.of(candidate("C1", "DOC-2", 7, complement)));

        JsonNode concept = concept(response, 0);
        assertEquals(2, concept.path("contenido").size());
        assertEquals(DEFINITION, descriptionOf(concept, 0));
        assertEquals(complement, descriptionOf(concept, 1));
        verify(client).generateStructured(anyString(),
                org.mockito.ArgumentMatchers.contains("Contenido ya existente"), anyMap());
    }

    // El juez usa los slots de llama.cpp; el valor configurado solo funciona como tope.
    @Test
    void usesModelSlotsAsConcurrencyUnlessCapIsLower() {
        var slots = java.util.OptionalInt.of(4);

        assertEquals(4, CurriculumGenerationService.effectiveConcurrency(0, slots));
        assertEquals(2, CurriculumGenerationService.effectiveConcurrency(2, slots));
        assertEquals(4, CurriculumGenerationService.effectiveConcurrency(8, slots));
        assertEquals(4, CurriculumGenerationService
                .effectiveConcurrency(0, java.util.OptionalInt.empty()));
        assertEquals(3, CurriculumGenerationService
                .effectiveConcurrency(3, java.util.OptionalInt.empty()));
    }

    private CurriculumGenerationResponse generate(
            JsonNode tree, List<CorrelacionRag> matches) {
        return service.generate(request(tree, matches));
    }

    private void modelReplies(String first, String... others) {
        var stubbing = when(client.generateStructured(anyString(), anyString(), anyMap()))
                .thenReturn(first);
        for (String other : others) {
            stubbing = stubbing.thenReturn(other);
        }
    }

    private String reply(String type, int candidate, String text) throws Exception {
        var node = mapper.createObjectNode();
        node.put("tipo", type);
        node.put("candidato", candidate);
        node.put("texto", text);
        return mapper.writeValueAsString(node);
    }

    private static String descriptionOf(JsonNode concept, int index) {
        return concept.path("contenido").get(index).path("descripcion").asString();
    }

    private static String sentence(int number) {
        return "Concepto " + number + " es una definicion numero " + number
                + " tomada literalmente del documento fuente.";
    }

    private static List<CorrelacionRag> candidatesFor(int total) {
        List<CorrelacionRag> candidates = new ArrayList<>();
        for (int number = 1; number <= total; number++) {
            candidates.add(candidate("C" + number, "DOC-1", number, sentence(number)));
        }
        return candidates;
    }

    private static CorrelacionRag candidate(
            String conceptId, String documentId, int index, String text) {
        return new CorrelacionRag(conceptId,
                documentId, "guia.pdf", index, text, "", "", 0.0, "LEXICA_DEFINICION");
    }

    private JsonNode tree(int concepts) throws Exception {
        StringBuilder children = new StringBuilder();
        for (int number = 1; number <= concepts; number++) {
            if (number > 1) {
                children.append(',');
            }
            children.append("{\"id\":\"C").append(number)
                    .append("\",\"tipo\":\"concepto\",\"nombre\":\"Concepto ")
                    .append(number).append("\",\"contenido\":[],\"hijos\":[]}");
        }
        return mapper.readTree("""
                {"id":"M","tipo":"materia","nombre":"Materia","hijos":[
                  {"id":"U","tipo":"unidad","nombre":"Unidad","hijos":[
                    {"id":"T","tipo":"tema","nombre":"Tema","hijos":[%s]}]}]}
                """.formatted(children));
    }

    private static CurriculumGenerationRequest request(
            JsonNode tree, List<CorrelacionRag> matches) {
        return new CurriculumGenerationRequest(
                "GRP-1", tree, "Materia",
                java.util.stream.IntStream.rangeClosed(1, 5)
                        .mapToObj(number -> new CurriculumGenerationRequest.FuenteNueva(
                                "DOC-" + number, "abc" + number, "guia" + number + ".pdf"))
                        .toList(),
                List.of(), "conservadora", matches);
    }

    private static JsonNode concept(CurriculumGenerationResponse response, int index) {
        return response.arbol().at("/hijos/0/hijos/0/hijos/" + index);
    }
}
