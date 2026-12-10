package com.minerva.aiservice.service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.stream.Collectors;

import com.minerva.aiservice.dto.QuizGenerationRequest;
import com.minerva.aiservice.dto.QuizGenerationRequest.ConceptInput;
import com.minerva.aiservice.service.QuizPromptParser.Elemento;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Etapa 1: decide cuántas preguntas hacer y sobre qué parte del currículo.
 * El modelo solo extrae lo que dice el docente; las cuentas las hace Java.
 */
final class QuizRequestInterpreter {
    static final int DEFAULT_QUESTIONS = 10;
    static final int MAX_QUESTIONS = 30;

    private static final Logger LOGGER =
            Logger.getLogger(QuizRequestInterpreter.class.getName());

    private static final String SYSTEM_PROMPT = """
            ## Rol
            Lees la solicitud de un docente que quiere un quiz y extraes su intención.
            No generes preguntas ni hagas cálculos.

            ## Reglas
            - "cantidadExplicita": número total de preguntas si el docente lo dice
              (p. ej. "quiz de 15 preguntas" → 15). Si no lo dice, 0.
            - "cantidadPorElemento" y "elemento": si pide un número por cada unidad,
              tema o subtema/concepto (p. ej. "2 preguntas de cada tema" → 2 y TEMA).
              Si no, 0 y NINGUNO. Un subtema es un CONCEPTO.
            - "unidades": números de unidad mencionados. Usa el número de la lista.
            - "temas" y "conceptos": nombres EXACTOS tomados de la lista del currículo
              que el docente menciona o describe. Si no menciona ninguno, listas vacías.
            - No inventes nombres que no estén en la lista.
            - Devuelve solo JSON conforme al esquema.
            """;

    record QuizSpec(
            int solicitadas,
            int total,
            boolean limiteAplicado,
            Elemento elemento,
            Integer porElemento,
            List<ConceptInput> alcance,
            String descripcionAlcance,
            List<String> advertencias,
            boolean cantidadExplicita,
            List<Cuota> cuotas) {

        QuizSpec {
            cuotas = cuotas == null ? List.of() : List.copyOf(cuotas);
        }

        /** Sin cantidad pedida por el docente (se usó el valor por defecto). */
        QuizSpec(int solicitadas, int total, boolean limiteAplicado, Elemento elemento,
                Integer porElemento, List<ConceptInput> alcance, String descripcionAlcance,
                List<String> advertencias) {
            this(solicitadas, total, limiteAplicado, elemento, porElemento, alcance,
                    descripcionAlcance, advertencias, false, List.of());
        }

        QuizSpec(int solicitadas, int total, boolean limiteAplicado, Elemento elemento,
                Integer porElemento, List<ConceptInput> alcance, String descripcionAlcance,
                List<String> advertencias, boolean cantidadExplicita) {
            this(solicitadas, total, limiteAplicado, elemento, porElemento, alcance,
                    descripcionAlcance, advertencias, cantidadExplicita, List.of());
        }
    }

    /**
     * Parte del quiz pedida para unidades concretas ("5 de la unidad 1 y 5 de la
     * unidad 2"). {@code cantidad} ya viene ajustada al máximo por quiz.
     */
    record Cuota(int cantidad, List<Integer> unidades) {
        Cuota {
            unidades = List.copyOf(unidades);
        }

        String etiqueta() {
            if (unidades.size() == 1) {
                return "la Unidad " + unidades.get(0);
            }
            List<String> names = unidades.stream().map(String::valueOf).toList();
            return "las unidades " + String.join(", ", names.subList(0, names.size() - 1))
                    + " y " + names.get(names.size() - 1);
        }
    }

    private record Extraction(
            int cantidadExplicita,
            int cantidadPorElemento,
            Elemento elemento,
            List<Integer> unidades,
            List<String> temas,
            List<String> conceptos) {
        static final Extraction EMPTY = new Extraction(
                0, 0, Elemento.NINGUNO, List.of(), List.of(), List.of());
    }

    private final AiModelClient client;
    private final ObjectMapper objectMapper;
    private final ModelCallRetry retry;

    QuizRequestInterpreter(
            AiModelClient client,
            ObjectMapper objectMapper,
            ModelCallRetry retry) {
        this.client = client;
        this.objectMapper = objectMapper;
        this.retry = retry;
    }

    QuizSpec interpret(QuizGenerationRequest request) {
        String prompt = request.prompt();
        List<ConceptInput> concepts = request.concepts();
        List<String> warnings = new ArrayList<>();
        Extraction model = extractWithModel(prompt, concepts);
        Set<Integer> mentioned = QuizPromptParser.numbersMentioned(prompt);
        String normalizedPrompt = QuizText.normalize(prompt);

        // Alcance: unidades.
        List<Integer> unitNumbers = QuizPromptParser.unitNumbers(prompt);
        if (unitNumbers.isEmpty() && normalizedPrompt.contains("unidad")) {
            unitNumbers = model.unidades().stream()
                    .filter(mentioned::contains)
                    .toList();
        }
        Set<Integer> existingUnits = concepts.stream()
                .map(ConceptInput::unidadNumero)
                .filter(number -> number != null)
                .collect(Collectors.toCollection(LinkedHashSet::new));
        List<Integer> units = new ArrayList<>();
        for (Integer number : unitNumbers) {
            if (existingUnits.contains(number)) {
                units.add(number);
            } else {
                warnings.add("La unidad " + number + " no existe en el currículo del grupo.");
            }
        }
        List<ConceptInput> scope = units.isEmpty()
                ? concepts
                : concepts.stream()
                        .filter(concept -> units.contains(concept.unidadNumero()))
                        .toList();
        if (scope.isEmpty()) {
            scope = concepts;
        }

        // Alcance: temas y conceptos mencionados (literal en el prompt o por el modelo).
        Map<String, String> topics = new LinkedHashMap<>();
        Map<String, String> namedConcepts = new LinkedHashMap<>();
        for (ConceptInput concept : scope) {
            if (mentionsLiterally(normalizedPrompt, concept.temaNombre())) {
                topics.put(concept.temaKey(), concept.temaNombre());
            }
            if (mentionsLiterally(normalizedPrompt, concept.name())) {
                namedConcepts.put(concept.id(), concept.name());
            }
        }
        for (String name : model.temas()) {
            List<ConceptInput> matches = scope.stream()
                    .filter(concept -> QuizText.sameName(name, concept.temaNombre()))
                    .toList();
            if (matches.isEmpty()) {
                warnings.add("No se encontró el tema «" + name + "» en el alcance solicitado.");
            }
            matches.forEach(concept -> topics.put(concept.temaKey(), concept.temaNombre()));
        }
        for (String name : model.conceptos()) {
            List<ConceptInput> matches = scope.stream()
                    .filter(concept -> QuizText.sameName(name, concept.name()))
                    .toList();
            if (matches.isEmpty()) {
                warnings.add("No se encontró el subtema «" + name + "» en el alcance solicitado.");
            }
            matches.forEach(concept -> namedConcepts.put(concept.id(), concept.name()));
        }
        if (!topics.isEmpty() || !namedConcepts.isEmpty()) {
            List<ConceptInput> filtered = scope.stream()
                    .filter(concept -> topics.containsKey(concept.temaKey())
                            || namedConcepts.containsKey(concept.id()))
                    .toList();
            if (!filtered.isEmpty()) {
                scope = filtered;
            }
        }

        // Cantidad.
        Optional<QuizPromptParser.PerElement> perElement =
                QuizPromptParser.perElement(prompt);
        if (perElement.isEmpty()
                && model.cantidadPorElemento() > 0
                && model.elemento() != Elemento.NINGUNO
                && mentioned.contains(model.cantidadPorElemento())) {
            perElement = Optional.of(new QuizPromptParser.PerElement(
                    model.cantidadPorElemento(), model.elemento()));
        }
        Optional<Integer> explicit = QuizPromptParser.explicitCount(prompt);
        if (explicit.isEmpty()
                && model.cantidadExplicita() > 0
                && mentioned.contains(model.cantidadExplicita())) {
            explicit = Optional.of(model.cantidadExplicita());
        }

        // Cantidades por unidad ("5 de la unidad 1 y 5 de la unidad 2"): mandan sobre
        // la primera cantidad explícita, que solo vería el primer "5 preguntas".
        List<QuizPromptParser.UnitSegment> segments = QuizPromptParser.unitSegments(prompt).stream()
                .map(segment -> new QuizPromptParser.UnitSegment(segment.cantidad(),
                        segment.unidades().stream().filter(units::contains).toList()))
                .filter(segment -> !segment.unidades().isEmpty())
                .toList();

        Elemento elemento = Elemento.NINGUNO;
        Integer porElemento = null;
        int requested;
        List<Cuota> cuotas = List.of();
        if (!segments.isEmpty()) {
            requested = segments.stream().mapToInt(QuizPromptParser.UnitSegment::cantidad).sum();
            cuotas = cuotas(segments, Math.min(MAX_QUESTIONS, requested));
            // El reparto manda; si además se escribió un total distinto, se avisa.
            int sum = requested;
            QuizPromptParser.totalOutsideSegments(prompt)
                    .filter(stated -> stated != sum)
                    .ifPresent(stated -> warnings.add("Pediste " + stated
                            + (stated == 1 ? " pregunta" : " preguntas")
                            + ", pero el reparto por unidad suma " + sum
                            + "; se respeta el reparto."));
            explicit = Optional.of(requested);
        } else if (perElement.isPresent()) {
            elemento = perElement.get().elemento();
            porElemento = perElement.get().cantidad();
            requested = porElemento * countElements(scope, elemento);
        } else if (explicit.isPresent()) {
            requested = explicit.get();
        } else {
            requested = DEFAULT_QUESTIONS;
        }
        requested = Math.max(1, requested);
        boolean limited = requested > MAX_QUESTIONS;
        int total = Math.min(MAX_QUESTIONS, requested);
        if (limited) {
            warnings.add("Se solicitaron " + requested
                    + " preguntas; el máximo por quiz es " + MAX_QUESTIONS + ".");
        }

        // Varias unidades sin reparto ("un quiz de la unidad 1 y 2"): el total se
        // reparte parejo entre ellas. Si no, un solo bloque se llenaría con la
        // unidad que tenga más contenido y la otra quedaría fuera sin aviso.
        if (cuotas.isEmpty() && elemento == Elemento.NINGUNO && units.size() >= 2
                && topics.isEmpty() && namedConcepts.isEmpty()) {
            cuotas = cuotasParejas(units, total);
        }

        String description = cuotas.isEmpty()
                ? describe(units, topics.values(), namedConcepts.values())
                : cuotas.stream()
                        .map(cuota -> cuota.cantidad() + " de " + cuota.etiqueta()
                                .replaceFirst("^la ", "").replaceFirst("^las ", ""))
                        .collect(Collectors.joining(" y "));
        LOGGER.log(Level.INFO,
                "QUIZ_INTERPRETACION: solicitadas={0}, total={1}, elemento={2}, porElemento={3}, unidades={4}, temas={5}, conceptos={6}, alcance={7}, cuotas={8}",
                new Object[]{requested, total, elemento, porElemento, units,
                        topics.values(), namedConcepts.values(), scope.size(), cuotas});
        return new QuizSpec(requested, total, limited, elemento, porElemento,
                List.copyOf(scope), description, List.copyOf(warnings),
                perElement.isPresent() || explicit.isPresent(), cuotas);
    }

    /** Reparte el total parejo entre las unidades; las primeras reciben el sobrante. */
    static List<Cuota> cuotasParejas(List<Integer> units, int total) {
        List<Cuota> result = new ArrayList<>();
        int base = total / units.size();
        int extra = total % units.size();
        for (int i = 0; i < units.size(); i++) {
            int cantidad = base + (i < extra ? 1 : 0);
            if (cantidad > 0) {
                result.add(new Cuota(cantidad, List.of(units.get(i))));
            }
        }
        return result;
    }

    /** Cuotas por unidad; si la suma pasa del máximo, se reducen en proporción. */
    static List<Cuota> cuotas(List<QuizPromptParser.UnitSegment> segments, int total) {
        int requested = segments.stream().mapToInt(QuizPromptParser.UnitSegment::cantidad).sum();
        List<Cuota> result = new ArrayList<>();
        if (requested <= total) {
            segments.forEach(segment -> result.add(new Cuota(segment.cantidad(), segment.unidades())));
            return result;
        }
        int[] amounts = new int[segments.size()];
        int assigned = 0;
        for (int i = 0; i < segments.size(); i++) {
            amounts[i] = segments.get(i).cantidad() * total / requested;
            assigned += amounts[i];
        }
        for (int i = 0; assigned < total; i = (i + 1) % segments.size()) {
            amounts[i]++;
            assigned++;
        }
        for (int i = 0; i < segments.size(); i++) {
            result.add(new Cuota(amounts[i], segments.get(i).unidades()));
        }
        return result;
    }

    static int countElements(List<ConceptInput> scope, Elemento elemento) {
        return switch (elemento) {
            case UNIDAD -> (int) scope.stream().map(ConceptInput::unidadKey).distinct().count();
            case TEMA -> (int) scope.stream().map(ConceptInput::temaKey).distinct().count();
            case CONCEPTO -> scope.size();
            case NINGUNO -> 1;
        };
    }

    private static boolean mentionsLiterally(String normalizedPrompt, String name) {
        String normalized = QuizText.normalize(name);
        return normalized.length() >= 5
                && (" " + normalizedPrompt + " ").matches(
                        "(?s).*[^\\p{L}\\p{N}]" + java.util.regex.Pattern.quote(normalized)
                                + "[^\\p{L}\\p{N}].*");
    }

    private static String describe(
            List<Integer> units,
            java.util.Collection<String> topics,
            java.util.Collection<String> concepts) {
        List<String> parts = new ArrayList<>();
        if (units.size() == 1) {
            parts.add("Unidad " + units.get(0));
        } else if (!units.isEmpty()) {
            parts.add("Unidades " + units.stream().map(String::valueOf)
                    .collect(Collectors.joining(", ")));
        }
        if (!topics.isEmpty()) {
            parts.add("temas: " + String.join(", ", topics));
        }
        if (!concepts.isEmpty()) {
            parts.add("subtemas: " + String.join(", ", concepts));
        }
        return parts.isEmpty() ? "todo el temario" : String.join(" · ", parts);
    }

    private Extraction extractWithModel(String prompt, List<ConceptInput> concepts) {
        TaskCancellation.throwIfCancelled();
        try {
            String raw = retry.call("quiz-interpretacion", () ->
                    client.generateStructured(
                            SYSTEM_PROMPT,
                            userPrompt(prompt, concepts),
                            schema()));
            return parse(raw);
        } catch (CancellationException exception) {
            throw exception;
        } catch (RuntimeException exception) {
            if (Thread.currentThread().isInterrupted()) {
                throw new CancellationException("Generación cancelada.");
            }
            LOGGER.log(Level.WARNING,
                    "QUIZ_INTERPRETACION_SIN_MODELO: tipoError={0}, detalle={1}",
                    new Object[]{exception.getClass().getSimpleName(),
                            exception.getMessage()});
            return Extraction.EMPTY;
        }
    }

    private static String userPrompt(String prompt, List<ConceptInput> concepts) {
        StringBuilder builder = new StringBuilder("Solicitud del docente:\n")
                .append(prompt.trim())
                .append("\n\nCurrículo (unidad › tema › subtemas):\n");
        String lastUnit = null;
        String lastTopic = null;
        for (ConceptInput concept : concepts) {
            if (!concept.unidadKey().equals(lastUnit)) {
                lastUnit = concept.unidadKey();
                lastTopic = null;
                builder.append("- Unidad ")
                        .append(concept.unidadNumero() == null ? "?" : concept.unidadNumero())
                        .append(": ").append(concept.unidadNombre()).append('\n');
            }
            if (!concept.temaKey().equals(lastTopic)) {
                lastTopic = concept.temaKey();
                builder.append("  - Tema: ").append(concept.temaNombre()).append('\n');
            }
            builder.append("    - ").append(concept.name()).append('\n');
        }
        return builder.toString();
    }

    private Extraction parse(String raw) {
        JsonNode root;
        try {
            root = objectMapper.readTree(raw);
        } catch (RuntimeException exception) {
            return Extraction.EMPTY;
        }
        if (root == null || !root.isObject()) {
            return Extraction.EMPTY;
        }
        Elemento elemento;
        try {
            JsonNode value = root.path("elemento");
            elemento = Elemento.valueOf(value.isString() ? value.asString() : "NINGUNO");
        } catch (IllegalArgumentException exception) {
            elemento = Elemento.NINGUNO;
        }
        List<Integer> unidades = new ArrayList<>();
        root.path("unidades").forEach(node -> {
            if (node.isIntegralNumber()) {
                unidades.add(node.asInt());
            }
        });
        return new Extraction(
                Math.max(0, root.path("cantidadExplicita").asInt(0)),
                Math.max(0, root.path("cantidadPorElemento").asInt(0)),
                elemento,
                unidades,
                strings(root.path("temas")),
                strings(root.path("conceptos")));
    }

    private static List<String> strings(JsonNode node) {
        List<String> values = new ArrayList<>();
        node.forEach(item -> {
            if (item.isString() && !item.asString().isBlank()) {
                values.add(item.asString().trim());
            }
        });
        return values;
    }

    private static Map<String, Object> schema() {
        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("cantidadExplicita", Map.of("type", "integer", "minimum", 0));
        properties.put("cantidadPorElemento", Map.of("type", "integer", "minimum", 0));
        properties.put("elemento", Map.of(
                "type", "string",
                "enum", List.of("NINGUNO", "UNIDAD", "TEMA", "CONCEPTO")));
        properties.put("unidades", Map.of(
                "type", "array", "items", Map.of("type", "integer")));
        properties.put("temas", Map.of(
                "type", "array", "items", Map.of("type", "string")));
        properties.put("conceptos", Map.of(
                "type", "array", "items", Map.of("type", "string")));
        return Map.of(
                "type", "object",
                "properties", properties,
                "required", List.copyOf(properties.keySet()),
                "additionalProperties", false);
    }
}
