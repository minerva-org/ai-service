package com.minerva.aiservice.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.minerva.aiservice.dto.CurriculumGenerationRequest.CorrelacionRag;

import tools.jackson.databind.ObjectMapper;

class CurriculumConceptJudgeTest {
    private static final String DEFINITION =
            "Scrum es un marco de trabajo liviano que ayuda a generar valor.";
    private static final CurriculumConcept CONCEPT =
            new CurriculumConcept("C1", "Scrum", "Unidad > Scrum");

    private AiModelClient client;
    private CurriculumConceptJudge judge;

    @BeforeEach
    void setUp() {
        client = mock(AiModelClient.class);
        when(client.provider()).thenReturn("test");
        when(client.model()).thenReturn("modelo");
        judge = new CurriculumConceptJudge(client, new ObjectMapper(),
                ModelCallRetry.withBackoffs(List.of(Duration.ZERO)));
    }

    @Test
    void acceptsVerifiedDefinitionAndReportsItsSource() {
        answer("{\"tipo\":\"definicion\",\"candidato\":2,\"texto\":\"" + DEFINITION + "\"}");

        var result = judge.judge(CONCEPT, List.of(
                candidate(1, "Texto sobre Sprint Backlog que no define Scrum en absoluto."),
                candidate(2, DEFINITION)));

        assertTrue(result.relevante());
        assertEquals("definicion", result.tipo());
        assertEquals(2, result.fuente().indiceFragmento());
        assertEquals(List.of(DEFINITION), result.contenido());
    }

    @Test
    void sendsConceptNameAndEveryCandidateToTheModel() {
        answer("{\"tipo\":\"ninguna\",\"candidato\":0,\"texto\":\"\"}");

        judge.judge(CONCEPT, List.of(candidate(1, DEFINITION), candidate(2, "Otro texto largo.")));

        verify(client).generateStructured(anyString(),
                contains("Concepto: Scrum"), anyMap());
        verify(client).generateStructured(anyString(),
                contains("Candidato 2"), anyMap());
    }

    @Test
    void limitsTheEvidenceToFiveCandidates() {
        answer("{\"tipo\":\"ninguna\",\"candidato\":0,\"texto\":\"\"}");
        List<CorrelacionRag> many = java.util.stream.IntStream.rangeClosed(1, 9)
                .mapToObj(index -> candidate(index, "Texto numero " + index + " del documento."))
                .toList();

        judge.judge(CONCEPT, many);

        verify(client).generateStructured(anyString(),
                org.mockito.ArgumentMatchers.argThat(prompt -> prompt.contains("Candidato 5")
                        && !prompt.contains("Candidato 6")),
                anyMap());
    }

    @Test
    void asksForCorrectionWhenTheCandidateDoesNotExist() {
        when(client.generateStructured(anyString(), anyString(), anyMap()))
                .thenReturn("{\"tipo\":\"definicion\",\"candidato\":7,\"texto\":\"" + DEFINITION + "\"}")
                .thenReturn("{\"tipo\":\"definicion\",\"candidato\":1,\"texto\":\"" + DEFINITION + "\"}");

        var result = judge.judge(CONCEPT, List.of(candidate(1, DEFINITION)));

        assertTrue(result.relevante());
        verify(client).generateStructured(anyString(), contains("CORRECCIÓN"), anyMap());
    }

    @Test
    void retriesOnceWhenModelReturnsInvalidJson() {
        when(client.generateStructured(anyString(), anyString(), anyMap()))
                .thenReturn("esto no es json")
                .thenReturn("{\"tipo\":\"definicion\",\"candidato\":1,\"texto\":\"" + DEFINITION + "\"}");

        assertTrue(judge.judge(CONCEPT, List.of(candidate(1, DEFINITION))).relevante());
    }

    @Test
    void retriesWhenProviderReportsInvalidOrTruncatedOutput() {
        when(client.generateStructured(anyString(), anyString(), anyMap()))
                .thenThrow(new AiModelClient.ModelOutputTruncatedException("corto", ""))
                .thenReturn("{\"tipo\":\"definicion\",\"candidato\":1,\"texto\":\"" + DEFINITION + "\"}");

        assertTrue(judge.judge(CONCEPT, List.of(candidate(1, DEFINITION))).relevante());
    }

    @Test
    void givesUpAfterTwoInvalidAnswers() {
        answer("basura");

        var result = judge.judge(CONCEPT, List.of(candidate(1, DEFINITION)));

        assertFalse(result.relevante());
        verify(client, times(CurriculumConceptJudge.MAX_ATTEMPTS))
                .generateStructured(anyString(), anyString(), anyMap());
    }

    @Test
    void rejectsBlankAndOversizedQuotes() {
        String oversized = "Scrum ".repeat(200);
        when(client.generateStructured(anyString(), anyString(), anyMap()))
                .thenReturn("{\"tipo\":\"definicion\",\"candidato\":1,\"texto\":\"\"}")
                .thenReturn("{\"tipo\":\"definicion\",\"candidato\":1,\"texto\":\"" + oversized + "\"}");

        assertFalse(judge.judge(CONCEPT, List.of(candidate(1, oversized))).relevante());
    }

    @Test
    void retriesTemporaryProviderFailures() {
        when(client.generateStructured(anyString(), anyString(), anyMap()))
                .thenThrow(new AiModelClient.ProviderUnavailableException(
                        "caido", new RuntimeException()))
                .thenReturn("{\"tipo\":\"definicion\",\"candidato\":1,\"texto\":\"" + DEFINITION + "\"}");

        assertTrue(judge.judge(CONCEPT, List.of(candidate(1, DEFINITION))).relevante());
    }

    @Test
    void propagatesProviderFailuresAfterRetries() {
        when(client.generateStructured(anyString(), anyString(), anyMap()))
                .thenThrow(new AiModelClient.ProviderUnavailableException(
                        "caido", new RuntimeException()));

        assertThrows(AiModelClient.ProviderUnavailableException.class,
                () -> judge.judge(CONCEPT, List.of(candidate(1, DEFINITION))));
    }

    @Test
    void doesNotRetryRejectedRequests() {
        when(client.generateStructured(anyString(), anyString(), anyMap()))
                .thenThrow(new AiModelClient.ProviderRequestException(
                        401, new RuntimeException()));

        assertThrows(AiModelClient.ProviderRequestException.class,
                () -> judge.judge(CONCEPT, List.of(candidate(1, DEFINITION))));
        verify(client, times(1)).generateStructured(anyString(), anyString(), anyMap());
    }

    // Input: concepto que ya tiene una definición y un candidato nuevo que aporta otra cosa.
    // Resultado esperado: el prompt incluye lo existente y se acepta el texto distinto.
    @Test
    void addsDifferentContentToAConceptThatAlreadyHasSome() {
        String complement = "Scrum se organiza en sprints de duración fija, normalmente de dos semanas.";
        answer("{\"tipo\":\"informacion_relevante\",\"candidato\":1,\"texto\":\"" + complement + "\"}");
        var concept = new CurriculumConcept("C1", "Scrum", "Unidad > Scrum", List.of(DEFINITION));

        var result = judge.judge(concept, List.of(candidate(1, complement)));

        assertTrue(result.relevante());
        assertEquals(List.of(complement), result.contenido());
        verify(client).generateStructured(anyString(),
                contains("Contenido ya existente"), anyMap());
        verify(client).generateStructured(anyString(), contains(DEFINITION), anyMap());
    }

    // Input: el modelo vuelve a elegir justo lo que el concepto ya tiene.
    // Resultado esperado: se pide corregir y, si insiste, no se agrega nada.
    @Test
    void rejectsTextTheConceptAlreadyHas() {
        answer("{\"tipo\":\"definicion\",\"candidato\":1,\"texto\":\"" + DEFINITION + "\"}");
        var concept = new CurriculumConcept("C1", "Scrum", "Unidad > Scrum",
                List.of("scrum es un MARCO de trabajo liviano que ayuda a generar valor"));

        var result = judge.judge(concept, List.of(candidate(1, DEFINITION)));

        assertFalse(result.relevante());
        verify(client).generateStructured(anyString(),
                contains("ya está en el contenido existente"), anyMap());
    }

    // Un concepto sin contenido no debe mencionar contenido existente en el prompt.
    @Test
    void doesNotMentionExistingContentWhenThereIsNone() {
        answer("{\"tipo\":\"ninguna\",\"candidato\":0,\"texto\":\"\"}");

        judge.judge(CONCEPT, List.of(candidate(1, DEFINITION)));

        verify(client, times(0)).generateStructured(anyString(),
                contains("Contenido ya existente"), anyMap());
    }

    private void answer(String json) {
        when(client.generateStructured(anyString(), anyString(), anyMap())).thenReturn(json);
    }

    private static CorrelacionRag candidate(int index, String text) {
        return new CorrelacionRag("C1", "D1", "guia.pdf",
                index, text, "", "", 0.0, "LEXICA_DEFINICION");
    }
}
