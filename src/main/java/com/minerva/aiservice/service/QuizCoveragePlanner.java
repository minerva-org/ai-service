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
    /** Tope sugerido por subtema cuando el docente no pide una cantidad. */
    static final int MAX_PER_CONCEPT = 3;
    static final int UNLIMITED = Integer.MAX_VALUE / 2;
    private static final String CUOTA_KEY = "cuota-";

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

    /**
     * Capacidad del slot: la sugerida por el contenido, salvo que el docente haya
     * pedido una cantidad explícita; entonces cualquier subtema con contenido
     * puede recibir las preguntas que hagan falta. Sin contenido sigue siendo 0.
     */
    static int effectiveCapacity(ConceptInput concept, boolean cantidadExplicita) {
        int natural = capacity(concept);
        return cantidadExplicita && natural > 0 ? UNLIMITED : natural;
    }

    static QuizPlan plan(QuizSpec spec) {
        List<String> warnings = new ArrayList<>();
        Map<String, List<ConceptInput>> groups = groups(spec);
        Map<String, Integer> targets = targets(spec, groups.size());

        List<Slot> slots = new ArrayList<>();
        int planned = 0;
        for (Map.Entry<String, List<ConceptInput>> group : groups.entrySet()) {
            int target = targets.getOrDefault(group.getKey(), 0);
            List<ConceptInput> ordered = interleaveByTopic(group.getValue());
            List<Slot> groupSlots = ordered.stream()
                    .map(concept -> new Slot(concept, group.getKey(),
                            effectiveCapacity(concept, spec.cantidadExplicita()), 0))
                    .toList();
            int remaining = target;
            // Primero cobertura y la capacidad sugerida por el contenido (1–3 por subtema).
            for (int layer = 1; layer <= MAX_PER_CONCEPT && remaining > 0; layer++) {
                for (Slot slot : groupSlots) {
                    if (remaining == 0) {
                        break;
                    }
                    if (capacity(slot.concept) >= layer) {
                        slot.objetivo++;
                        remaining--;
                    }
                }
            }
            // Con cantidad explícita del docente, lo que falte se reparte en rondas
            // parejas entre los subtemas con contenido, sin el tope sugerido.
            boolean anyWithContent = groupSlots.stream().anyMatch(slot -> slot.capacidad > 0);
            while (spec.cantidadExplicita() && remaining > 0 && anyWithContent) {
                int min = groupSlots.stream().filter(slot -> slot.capacidad > 0)
                        .mapToInt(slot -> slot.objetivo).min().orElse(0);
                for (Slot slot : groupSlots) {
                    if (remaining == 0) {
                        break;
                    }
                    if (slot.capacidad > 0 && slot.objetivo == min) {
                        slot.objetivo++;
                        remaining--;
                    }
                }
            }
            int assigned = target - remaining;
            planned += assigned;
            String label = groupLabel(spec, group.getKey(), group.getValue());
            int suggested = groupSlots.stream().mapToInt(slot -> capacity(slot.concept)).sum();
            if (remaining == 0 && assigned > suggested) {
                // Cantidad explícita por encima de lo que el contenido sostiene con holgura.
                long withContent = groupSlots.stream().filter(slot -> slot.capacidad > 0).count();
                warnings.add("Con el contenido disponible en " + label + " se recomiendan hasta "
                        + suggested + (suggested == 1 ? " pregunta" : " preguntas")
                        + " (" + withContent + (withContent == 1 ? " subtema" : " subtemas")
                        + " con contenido); se generarán " + assigned
                        + ", así que algunas pueden tratar ideas parecidas.");
            }
            List<String> empty = group.getValue().stream()
                    .filter(concept -> !concept.hasContent())
                    .map(ConceptInput::name)
                    .distinct()
                    .toList();
            String emptyList = empty.isEmpty() ? "" : " Subtemas sin contenido: "
                    + empty.stream().limit(5).collect(Collectors.joining(", "))
                    + (empty.size() > 5 ? " y " + (empty.size() - 5) + " más" : "") + ".";
            if (remaining > 0 && !spec.cantidadExplicita() && assigned > 0) {
                // Sin cantidad pedida, el total por defecto solo es un tope: se produce lo
                // que el contenido válido sostiene. No es un faltante; solo se informa
                // qué subtemas quedaron fuera por no tener contenido.
                if (!empty.isEmpty()) {
                    warnings.add("Se planearon " + assigned
                            + (assigned == 1 ? " pregunta" : " preguntas")
                            + " con el contenido disponible en " + label + "." + emptyList);
                }
            } else if (remaining > 0) {
                warnings.add("Solo hay contenido para " + assigned + " de " + target
                        + " preguntas en " + label + "." + emptyList);
            }
            slots.addAll(groupSlots);
        }
        return new QuizPlan(spec, slots, planned, warnings);
    }

    private static Map<String, List<ConceptInput>> groups(QuizSpec spec) {
        Map<String, List<ConceptInput>> groups = new LinkedHashMap<>();
        if (!spec.cuotas().isEmpty()) {
            // Un grupo por cuota, aunque su unidad no tenga subtemas: así se avisa.
            for (int i = 0; i < spec.cuotas().size(); i++) {
                groups.put(CUOTA_KEY + i, new ArrayList<>());
            }
            for (ConceptInput concept : spec.alcance()) {
                for (int i = 0; i < spec.cuotas().size(); i++) {
                    if (spec.cuotas().get(i).unidades().contains(concept.unidadNumero())) {
                        groups.get(CUOTA_KEY + i).add(concept);
                        break;
                    }
                }
            }
            return groups;
        }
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
        if (!spec.cuotas().isEmpty()) {
            for (int i = 0; i < spec.cuotas().size(); i++) {
                targets.put(CUOTA_KEY + i, spec.cuotas().get(i).cantidad());
            }
            return targets;
        }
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

    private static String groupLabel(QuizSpec spec, String key, List<ConceptInput> concepts) {
        if (key.startsWith(CUOTA_KEY)) {
            return spec.cuotas().get(Integer.parseInt(key.substring(CUOTA_KEY.length()))).etiqueta();
        }
        if (concepts.isEmpty()) {
            return spec.descripcionAlcance();
        }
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
