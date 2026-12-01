package com.minerva.aiservice.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.minerva.aiservice.dto.CurriculumGenerationRequest.CorrelacionRag;

class CurriculumCorrelationResolverTest {

    @Test
    void groupsByConceptKeepingTheBackendOrder() {
        Map<String, List<CorrelacionRag>> grouped =
                CurriculumCorrelationResolver.groupByConcept(List.of(
                        match("C1", "primero", 0.9),
                        match("C2", "otro", 0.1),
                        match("C1", "segundo", 0.1)));

        assertEquals("primero", grouped.get("C1").get(0).texto());
        assertEquals("segundo", grouped.get("C1").get(1).texto());
        assertEquals(2, grouped.size());
    }

    @Test
    void limitsToFiveCandidates() {
        List<CorrelacionRag> matches = new ArrayList<>();
        for (int index = 0; index < 9; index++) {
            matches.add(match("C1", "texto " + index, 0.1));
        }

        assertEquals(5, CurriculumCorrelationResolver.matchesForConcept(
                new CurriculumConcept("C1", "Scrum", "ruta"),
                CurriculumCorrelationResolver.groupByConcept(matches)).size());
    }

    @Test
    void returnsNothingForUnknownConceptOrNullInput() {
        assertTrue(CurriculumCorrelationResolver.matchesForConcept(
                new CurriculumConcept("C9", "X", "ruta"),
                CurriculumCorrelationResolver.groupByConcept(
                        List.of(match("C1", "texto", 0.1)))).isEmpty());
        assertTrue(CurriculumCorrelationResolver.groupByConcept(null).isEmpty());
    }

    private static CorrelacionRag match(String conceptId, String text, double distance) {
        return new CorrelacionRag(conceptId, "D1", "guia.pdf",
                1, text, "", "", distance, "LEXICA");
    }
}
