package com.minerva.aiservice.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.minerva.aiservice.dto.CurriculumGenerationRequest;
import com.minerva.aiservice.dto.CurriculumGenerationResponse;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

class CurriculumGenerationServiceTest {

    private PdfTextExtractor pdfTextExtractor;
    private AiModelClient aiModelClient;
    private ObjectMapper objectMapper;
    private CurriculumGenerationService service;

    @BeforeEach
    void setUp() {
        pdfTextExtractor = mock(PdfTextExtractor.class);
        aiModelClient = mock(AiModelClient.class);
        objectMapper = new ObjectMapper();
        service = new CurriculumGenerationService(
                aiModelClient,
                objectMapper);
    }

    @Test
    void addsRelevantContentToMatchingConcept() throws Exception {
        JsonNode tree = objectMapper.readTree("""
                {
                  "id":"MAT-1",
                  "tipo":"materia",
                  "nombre":"Ingenieria de Software",
                  "hijos":[
                    {"id":"UNI-1","tipo":"unidad","nombre":"Calidad","hijos":[
                      {"id":"TEM-1","tipo":"tema","nombre":"Fiabilidad","hijos":[
                        {"id":"CON-1","tipo":"concepto","nombre":"Metrica de fiabilidad","contenido":[],"hijos":[]}
                      ]}
                    ]}
                  ]
                }
                """);
        CurriculumGenerationRequest request = requestWithMatch(
                tree, "CON-1");
        when(aiModelClient.generateStructured(
                anyString(), anyString(), anyMap()))
                .thenReturn("""
                        {"relevante":true,"contenido":["La fiabilidad puede medirse con la frecuencia de fallos."]}
                        """);

        CurriculumGenerationResponse response = service.generate(request, null);

        JsonNode concept = response.arbol().at("/hijos/0/hijos/0/hijos/0");
        assertEquals("con_contenido",
                concept.path("estadoConcepto").asString());
        assertEquals("La fiabilidad puede medirse con la frecuencia de fallos.",
                concept.path("contenido").get(0).path("descripcion").asText());
        assertTrue(response.errores().isEmpty());
    }

    @Test
    void rejectsIrrelevantConceptMatch() throws Exception {
        JsonNode tree = conceptTree();
        CurriculumGenerationRequest request = requestWithMatch(tree, "CON-1");
        when(aiModelClient.generateStructured(
                anyString(), anyString(), anyMap()))
                .thenReturn("{\"relevante\":false,\"contenido\":[]}");

        CurriculumGenerationResponse response = service.generate(request, null);

        assertFalse(response.errores().isEmpty());
        assertEquals("SIN_INFORMACION_RELEVANTE",
                response.errores().get(0).codigo());
        assertTrue(response.fuentesProcesadas().isEmpty());
        assertEquals("sin_contenido",
                response.arbol().at("/hijos/0/hijos/0/hijos/0/estadoConcepto")
                        .asString());
    }

    @Test
    void rejectsQuestionOrInstructionFromConceptEvidence() throws Exception {
        JsonNode tree = conceptTree();
        CurriculumGenerationRequest request = requestWithMatch(tree, "CON-1");
        when(aiModelClient.generateStructured(
                anyString(), anyString(), anyMap()))
                .thenReturn("""
                        {"relevante":true,"contenido":["Sugiera una metrica para el sistema ferroviario."]}
                        """);

        CurriculumGenerationResponse response = service.generate(request, null);

        assertFalse(response.errores().isEmpty());
        assertEquals(0,
                response.arbol().at("/hijos/0/hijos/0/hijos/0/contenido")
                        .size());
    }

    @Test
    void doesNotAddDuplicateDescription() throws Exception {
        JsonNode tree = objectMapper.readTree("""
                {
                  "id":"MAT-1","tipo":"materia","nombre":"Materia","hijos":[
                    {"id":"UNI-1","tipo":"unidad","nombre":"Unidad","hijos":[
                      {"id":"TEM-1","tipo":"tema","nombre":"Tema","hijos":[
                        {"id":"CON-1","tipo":"concepto","nombre":"Concepto",
                         "contenido":[{"id":"CT-1","descripcion":"La fiabilidad mide fallos.","origen":"materia"}],
                         "hijos":[]}
                      ]}
                    ]}
                  ]
                }
                """);
        CurriculumGenerationRequest request = requestWithMatch(tree, "CON-1");
        when(aiModelClient.generateStructured(
                anyString(), anyString(), anyMap()))
                .thenReturn("""
                        {"relevante":true,"contenido":["La fiabilidad mide fallos."]}
                        """);

        CurriculumGenerationResponse response = service.generate(request, null);

        assertEquals(1,
                response.arbol().at("/hijos/0/hijos/0/hijos/0/contenido")
                        .size());
        assertTrue(response.errores().isEmpty()
                || response.errores().get(0).codigo().equals(
                        "SIN_INFORMACION_RELEVANTE"));
    }

    @Test
    void propagatesProviderFailureInsteadOfMarkingMatchIrrelevant() throws Exception {
        JsonNode tree = conceptTree();
        CurriculumGenerationRequest request = requestWithMatch(tree, "CON-1");
        when(aiModelClient.generateStructured(
                anyString(), anyString(), anyMap()))
                .thenThrow(new AiModelClient.ProviderUnavailableException(
                        "Proveedor no disponible",
                        new RuntimeException("timeout")));

        org.junit.jupiter.api.Assertions.assertThrows(
                AiModelClient.ProviderUnavailableException.class,
                () -> service.generate(request, null));
    }

    @Test
    void remapsCorrelationByRouteWhenCurrentIdDiffers() throws Exception {
        JsonNode tree = conceptTree();
        CurriculumGenerationRequest request =
                new CurriculumGenerationRequest(
                        "GRP-1",
                        tree,
                        "Materia",
                        List.of(),
                        List.of(),
                        "conservadora",
                        List.of(new CurriculumGenerationRequest.CorrelacionRag(
                                "CONCEPTO",
                                "ID-CATALOGO-DISTINTO",
                                "/Materia/Unidad/Tema/Concepto",
                                "DOC-1",
                                "fuente.pdf",
                                3,
                                "La fiabilidad puede medirse.",
                                0.20)));
        when(aiModelClient.generateStructured(
                anyString(), anyString(), anyMap()))
                .thenReturn("""
                        {"relevante":true,"contenido":["La fiabilidad puede medirse."]}
                        """);

        CurriculumGenerationResponse response = service.generate(request, null);

        assertEquals(1,
                response.arbol().at("/hijos/0/hijos/0/hijos/0/contenido")
                        .size());
    }

    private JsonNode conceptTree() throws Exception {
        return objectMapper.readTree("""
                {
                  "id":"MAT-1","tipo":"materia","nombre":"Materia","hijos":[
                    {"id":"UNI-1","tipo":"unidad","nombre":"Unidad","hijos":[
                      {"id":"TEM-1","tipo":"tema","nombre":"Tema","hijos":[
                        {"id":"CON-1","tipo":"concepto","nombre":"Concepto","estadoConcepto":"sin_contenido","contenido":[],"hijos":[]}
                      ]}
                    ]}
                  ]
                }
                """);
    }

    private CurriculumGenerationRequest requestWithMatch(
            JsonNode tree,
            String conceptId) {
        return new CurriculumGenerationRequest(
                "GRP-1",
                tree,
                "Materia",
                List.of(),
                List.of(),
                "conservadora",
                List.of(new CurriculumGenerationRequest.CorrelacionRag(
                        "CONCEPTO",
                        conceptId,
                        "/Materia/Unidad/Tema/Concepto",
                        "DOC-1",
                        "fuente.pdf",
                        3,
                        "La fiabilidad puede medirse con la frecuencia de fallos.",
                        0.20)));
    }
}
