package com.minerva.aiservice.service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import com.minerva.aiservice.dto.QuizGenerationRequest.ConceptInput;
import com.minerva.aiservice.dto.QuizGenerationRequest.ContentInput;
import com.minerva.aiservice.service.QuizPromptParser.Elemento;
import com.minerva.aiservice.service.QuizRequestInterpreter.QuizSpec;

/**
 * Etapa 2: reparte las preguntas entre conceptos antes de generar nada.
 * Prioriza abarcar más subtemas y nunca pide más de lo que el contenido
 * de un concepto puede sostener.
 */
final class QuizCoveragePlanner {
    static final int MAX_PER_CONCEPT = 3;

    /** Un concepto del alcance con su cuota en el plan. */
    static final class Slot {
        final ConceptInput concept;
        final String grupo;
        final int capacidad;
        int objetivo;

        Slot(ConceptInput concept, String grupo, int capacidad, int objetivo) {
            this.concept = concept;
            this.grupo = grupo;
            this.capacidad = capacidad;
            this.objetivo = objetivo;
        }

        int libre() {
            return capacidad - objetivo;
        }
    }

    record QuizPlan(
            QuizSpec spec,
            List<Slot> slots,
            int planificadas,
            List<String> advertencias) {

        List<Slot> asignados() {
            return slots.stream().filter(slot -> slot.objetivo > 0).toList();
        }
    }

    private QuizCoveragePlanner() {
    }

    static int capacity(ConceptInput concept) {
        if (!concept.hasContent()) {
            return 0;
        }
        List<String> items = concept.content().stream()
                .map(ContentInput::description)
                .filter(text -> text != null && !text.isBlank())
                .toList();
        int chars = items.stream().mapToInt(String::length).sum();
        if (items.size() <= 1 && chars < 120) {
            return 1;
        }
        if (items.size() >= 3 || chars >= 600) {
            return MAX_PER_CONCEPT;
        }
        return 2;
    }

    static QuizPlan plan(QuizSpec spec) {
        List<String> warnings = new ArrayList<>();
        Map<String, List<ConceptInput>> groups = groups(spec);
        Map<String, Integer> targets = targets(spec, groups.size());

        List<Slot> slots = new ArrayList<>();
        int planned = 0;
        for (Map.Entry<String, List<ConceptInput>> group : groups.entrySet()) {
            int target = targets.getOrDefault(group.getKey(), 0);
            List<Slot> groupSlots = interleaveByTopic(group.getValue()).stream()
                    .map(concept -> new Slot(concept, group.getKey(), capacity(concept), 0))
                    .toList();
            int remaining = target;
            for (int layer = 1; layer <= MAX_PER_CONCEPT && remaining > 0; layer++) {
                for (Slot slot : groupSlots) {
                    if (remaining == 0) {
                        break;
                    }
                    if (slot.capacidad >= layer) {
                        slot.objetivo++;
                        remaining--;
                    }
                }
            }
            int assigned = target - remaining;
            planned += assigned;
            if (remaining > 0) {
                String label = groupLabel(spec, group.getValue());
                StringBuilder warning = new StringBuilder("Solo hay contenido para ")
                        .append(assigned).append(" de ").append(target)
                        .append(" preguntas en ").append(label).append('.');
                List<String> empty = group.getValue().stream()
                        .filter(concept -> !concept.hasContent())
                        .map(ConceptInput::name)
                        .distinct()
                        .toList();
                if (!empty.isEmpty()) {
                    warning.append(" Subtemas sin contenido: ")
                            .append(empty.stream().limit(5).collect(Collectors.joining(", ")))
                            .append(empty.size() > 5 ? " y " + (empty.size() - 5) + " más" : "")
                            .append('.');
                }
                warnings.add(warning.toString());
            }
            slots.addAll(groupSlots);
        }
        return new QuizPlan(spec, slots, planned, warnings);
    }

    private static Map<String, List<ConceptInput>> groups(QuizSpec spec) {
        Map<String, List<ConceptInput>> groups = new LinkedHashMap<>();
        for (ConceptInput concept : spec.alcance()) {
            String key = switch (spec.elemento()) {
                case UNIDAD -> concept.unidadKey();
                case TEMA -> concept.temaKey();
                case CONCEPTO -> concept.id();
                case NINGUNO -> "alcance";
            };
            groups.computeIfAbsent(key, ignored -> new ArrayList<>()).add(concept);
        }
        return groups;
    }

    /** Cuota por grupo: n por elemento, o todo al único grupo. Si hubo tope, se reparte parejo. */
    private static Map<String, Integer> targets(QuizSpec spec, int groupCount) {
        Map<String, Integer> targets = new LinkedHashMap<>();
        if (groupCount == 0) {
            return targets;
        }
        List<String> keys = new ArrayList<>(groups(spec).keySet());
        if (spec.elemento() == Elemento.NINGUNO) {
            targets.put(keys.get(0), spec.total());
            return targets;
        }
        int base = spec.total() / groupCount;
        int extra = spec.total() % groupCount;
        for (int i = 0; i < keys.size(); i++) {
            targets.put(keys.get(i), base + (i < extra ? 1 : 0));
        }
        return targets;
    }

    /**
     * Orden de reparto: el primer subtema de cada tema, luego el segundo, etc.
     * Así un quiz corto toca más temas en vez de agotar el primero.
     */
    static List<ConceptInput> interleaveByTopic(List<ConceptInput> concepts) {
        Map<String, List<ConceptInput>> byTopic = new LinkedHashMap<>();
        for (ConceptInput concept : concepts) {
            byTopic.computeIfAbsent(concept.temaKey(), ignored -> new ArrayList<>())
                    .add(concept);
        }
        List<ConceptInput> ordered = new ArrayList<>();
        int depth = byTopic.values().stream().mapToInt(List::size).max().orElse(0);
        for (int i = 0; i < depth; i++) {
            for (List<ConceptInput> topic : byTopic.values()) {
                if (i < topic.size()) {
                    ordered.add(topic.get(i));
                }
            }
        }
        return ordered;
    }

    private static String groupLabel(QuizSpec spec, List<ConceptInput> concepts) {
        ConceptInput first = concepts.get(0);
        return switch (spec.elemento()) {
            case UNIDAD -> first.unidadNumero() != null
                    ? "la Unidad " + first.unidadNumero()
                    : "la unidad «" + first.unidadNombre() + "»";
            case TEMA -> "el tema «" + first.temaNombre() + "»";
            case CONCEPTO -> "el subtema «" + first.name() + "»";
            case NINGUNO -> spec.descripcionAlcance();
        };
    }
}
