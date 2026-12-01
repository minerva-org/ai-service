package com.minerva.aiservice.service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.minerva.aiservice.dto.CurriculumGenerationRequest.CorrelacionRag;

final class CurriculumCorrelationResolver {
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
        for (List<CorrelacionRag> list : grouped.values()) {
            list.sort(java.util.Comparator.comparingDouble(
                    CorrelacionRag::distancia));
        }
        return grouped;
    }

    static List<CorrelacionRag> matchesForConcept(
            CurriculumConcept concept,
            Map<String, List<CorrelacionRag>> byConcept) {
        List<CorrelacionRag> exact = byConcept.get(concept.id());
        if (exact != null && !exact.isEmpty()) {
            return exact.stream()
                    .limit(1)
                    .toList();
        }

        List<CorrelacionRag> fallback = new ArrayList<>();
        for (List<CorrelacionRag> matches : byConcept.values()) {
            for (CorrelacionRag match : matches) {
                String normalizedRoute =
                        CurriculumTextPolicy.normalizeName(match.ruta());
                String normalizedConceptRoute =
                        CurriculumTextPolicy.normalizeName(concept.ruta());
                String normalizedConceptName =
                        CurriculumTextPolicy.normalizeName(concept.name());
                boolean routeMatch =
                        !normalizedConceptRoute.isBlank()
                                && normalizedRoute.contains(normalizedConceptRoute);
                boolean nameMatch =
                        !normalizedConceptName.isBlank()
                                && normalizedRoute.contains(normalizedConceptName);
                if (routeMatch || nameMatch) {
                    fallback.add(match);
                }
                if (fallback.size() >= 1) {
                    return List.copyOf(fallback);
                }
            }
        }
        return List.of();
    }
}
