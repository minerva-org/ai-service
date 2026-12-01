package com.minerva.aiservice.service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.minerva.aiservice.dto.CurriculumGenerationRequest.CorrelacionRag;

final class CurriculumCorrelationResolver {
    static final int MAX_CANDIDATES = 5;

    private CurriculumCorrelationResolver() {
    }

    static Map<String, List<CorrelacionRag>> groupByConcept(
            List<CorrelacionRag> matches) {
        Map<String, List<CorrelacionRag>> grouped = new LinkedHashMap<>();
        if (matches == null) {
            return grouped;
        }
        for (CorrelacionRag match : matches) {
            grouped.computeIfAbsent(match.nodoId(), id -> new ArrayList<>())
                    .add(match);
        }
        return grouped;
    }

    /** El backend ya entrega los candidatos priorizados; aquí solo se limitan. */
    static List<CorrelacionRag> matchesForConcept(
            CurriculumConcept concept,
            Map<String, List<CorrelacionRag>> byConcept) {
        List<CorrelacionRag> matches = byConcept.get(concept.id());
        if (matches == null) {
            return List.of();
        }
        return matches.stream().limit(MAX_CANDIDATES).toList();
    }
}
