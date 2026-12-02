package com.minerva.aiservice.service;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.ArrayList;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.LinkedHashMap;

import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import com.minerva.aiservice.dto.DocumentExtractionResponse;

import jakarta.validation.Validator;
import lombok.RequiredArgsConstructor;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Service
@RequiredArgsConstructor
public class DocumentExtractionService {

    private static final Logger LOGGER =
            Logger.getLogger(DocumentExtractionService.class.getName());

    private final DocumentTextExtractor documentTextExtractor;
    private final PdfTextExtractor pdfTextExtractor;
    private final AiModelClient aiModelClient;
    private final Validator validator;
    private final ObjectMapper objectMapper;

    private static final int MAX_NATIVE_PDF_PAGES = 100;
    private static final int CURRICULUM_CHUNK_SIZE = 1500;
    private static final int CURRICULUM_CHUNK_OVERLAP = 150;
    private static final int MIN_RETRY_CHUNK_SIZE = 300;

    // Secciones de un plan de estudios que no son temario; coincidencia exacta
    // para no descartar temas legítimos como "Evaluación del protocolo".
    private static final java.util.Set<String> ADMINISTRATIVE_SECTIONS = java.util.Set.of(
            "datos generales de la asignatura",
            "presentacion",
            "caracterizacion de la asignatura",
            "intencion didactica",
            "participantes en el diseno y seguimiento curricular del programa",
            "competencias a desarrollar",
            "competencia s a desarrollar",
            "competencias especificas de la asignatura",
            "competencias previas",
            "competencias genericas",
            "actividades de aprendizaje",
            "actividades de aprendizaje de los temas",
            "practica s",
            "practicas",
            "proyecto de asignatura",
            "evaluacion por competencias",
            "criterios de evaluacion",
            "fuentes de informacion",
            "bibliografia",
            "referencias bibliograficas");

    public DocumentExtractionResponse extract(MultipartFile document) {
        return extract(document, ignored -> {});
    }

    public DocumentExtractionResponse extract(
            MultipartFile document,
            Consumer<String> progress) {
        String systemPrompt = """
                Actúa como docente. Extrae la jerarquía curricular del TEMARIO
                de un plan de estudios: unidad -> tema -> concepto.

                Alcance (lo más importante):
                - Extrae únicamente lo que aparece en el temario o contenido
                  temático: la tabla o lista de temas y subtemas numerados.
                - Ignora todo lo demás, aunque mencione temas: presentación o
                  caracterización de la asignatura, intención didáctica,
                  competencias (específicas, genéricas y previas), actividades de
                  aprendizaje, prácticas, proyecto de la asignatura, evaluación,
                  fuentes de información o bibliografía, datos generales y
                  participantes en el diseño curricular.
                - Un texto que solo describe o resume los temas (por ejemplo
                  "En el tema I se busca...") no es temario.
                - Si el fragmento no contiene temario, devuelve {"units":[]}.

                Correspondencia con la jerarquía:
                - Si el temario tiene columnas Unidad / Temas / Subtemas, son
                  unidad, tema y concepto respectivamente.
                - Si solo tiene Temas / Subtemas, cada tema numerado (1, 2, 3)
                  es una unidad; sus subtemas de primer nivel (1.1, 1.2) son
                  temas y los de segundo nivel (1.1.1) son conceptos. Si un
                  subtema no tiene subniveles, úsalo como tema y también como su
                  único concepto, con el mismo nombre.

                Reglas:
                - Usa solo el fragmento recibido.
                - Conserva los nombres originales y el orden, sin la numeración
                  de la lista (escribe "Estructura del protocolo", no "1.1.1").
                - No añadas conocimiento externo.
                - Rechaza nombres placeholders: "el primero", "el segundo",
                  "el tercero", "el cuarto", "concepto 1", "tema 1" o similares.
                - No uses portadas, créditos, créditos SATCA, datos
                  administrativos, firma, fecha ni objetivos generales como
                  unidades, temas o conceptos.
                - "Sistema de Asignación y Transferencia de Créditos Académicos"
                  no es contenido curricular; omite esa sección completa.
                - No dupliques unidades, temas o conceptos con nombres equivalentes.
                - Un concepto debe ser concreto y verificable en el fragmento.
                - Omite ramas incompletas.
                - Devuelve exclusivamente JSON con esta forma:
                  {"units":[{"name":"Unidad","topics":[{"name":"Tema","concepts":[{"name":"Concepto"}]}]}]}
                """;

        Map<String, Object> schema = DocumentExtractionSchema.schema();
        progress.accept("Validando y extrayendo el documento");
        String raw;
        if (aiModelClient.supportsNativePdfInput() && isPdf(document)) {
            byte[] pdf = pdfTextExtractor.validateAndRead(document, MAX_NATIVE_PDF_PAGES);
            raw = aiModelClient.generateStructuredWithPdf(
                    systemPrompt,
                    "Analiza el PDF adjunto completo como plan de estudio. "
                            + "Incluye todas sus páginas en el análisis.",
                    pdf,
                    schema);
        } else {
            String text = documentTextExtractor.extract(document);
            text = restrictToSyllabus(text, progress);
            raw = extractAcrossChunks(
                    systemPrompt,
                    text,
                    schema,
                    progress);
        }

        JsonNode tree;
        try {
            tree = objectMapper.reader()
                    .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .with(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                    .readTree(raw);
        } catch (JacksonException exception) {
            throw new AiModelClient.InvalidModelResponseException(
                    "El proveedor devolvió JSON inválido.", exception);
        }

        List<String> hierarchyErrors = DocumentExtractionSchema.validate(tree);
        if (!hierarchyErrors.isEmpty()) {
            throw new IncompleteHierarchyException(hierarchyErrors);
        }

        try {
            DocumentExtractionResponse result =
                    parseDocumentResponseStrict(raw);
            ensureValid(result);
            return result;
        } catch (JacksonException exception) {
            throw new AiModelClient.InvalidModelResponseException(
                    "El proveedor devolvió JSON inválido.", exception);
        }
    }

    /**
     * Se analiza solo el temario cuando se puede ubicar; en formatos que no se
     * reconocen se analiza todo el texto y el prompt y los filtros hacen el resto.
     */
    private String restrictToSyllabus(String text, Consumer<String> progress) {
        return SyllabusSectionLocator.locate(text)
                .map(section -> {
                    LOGGER.log(Level.INFO,
                            "TEMARIO_LOCALIZADO: caracteresTemario={0}, caracteresDocumento={1}",
                            new Object[]{section.length(), text.length()});
                    progress.accept("Temario localizado en el documento");
                    return section;
                })
                .orElseGet(() -> {
                    LOGGER.log(Level.INFO,
                            "TEMARIO_NO_LOCALIZADO: caracteresDocumento={0}",
                            text.length());
                    return text;
                });
    }

    private String extractAcrossChunks(
            String systemPrompt,
            String text,
            Map<String, Object> schema,
            Consumer<String> progress) {
        List<String> chunks = TextChunker.chunk(
                text,
                CURRICULUM_CHUNK_SIZE,
                CURRICULUM_CHUNK_OVERLAP);
        if (chunks.isEmpty()) {
            throw new DocumentTextExtractor.NoExtractableTextException(
                    "El documento no contiene texto extraíble.");
        }
        progress.accept("Documento dividido en " + chunks.size()
                + " fragmentos con intersección");

        LinkedHashMap<String, DocumentExtractionResponse.UnitDTO> units =
                new LinkedHashMap<>();
        for (int index = 0; index < chunks.size(); index++) {
            TaskCancellation.throwIfCancelled();
            progress.accept("Analizando fragmento "
                    + (index + 1) + " de " + chunks.size());
            mergeUnits(units, extractChunk(
                    systemPrompt,
                    chunks.get(index),
                    "fragmento " + (index + 1) + " de " + chunks.size(),
                    schema,
                    index).units());
        }
        progress.accept("Fusionando fragmentos y validando la jerarquía");

        DocumentExtractionResponse merged =
                new DocumentExtractionResponse(List.copyOf(units.values()));
        ensureValid(merged);
        try {
            return objectMapper.writeValueAsString(merged);
        } catch (JacksonException exception) {
            throw new AiModelClient.InvalidModelResponseException(
                    "No se pudo serializar la jerarquía curricular fusionada.",
                    exception);
        }
    }

    /**
     * Si el modelo se queda sin tokens de salida (bucle o respuesta extensa),
     * divide el fragmento en mitades y fusiona sus resultados.
     */
    private DocumentExtractionResponse extractChunk(
            String systemPrompt,
            String chunk,
            String label,
            Map<String, Object> schema,
            int chunkIndex) {
        try {
            String raw = aiModelClient.generateStructured(
                    systemPrompt,
                    "Contenido del documento de plan de estudio (" + label + "):\n"
                            + "<document>\n" + chunk + "\n</document>",
                    schema);
            return parseChunk(raw, chunkIndex);
        } catch (AiModelClient.ModelOutputTruncatedException exception) {
            if (chunk.length() < MIN_RETRY_CHUNK_SIZE * 2) {
                throw exception;
            }
            List<String> halves = splitInHalf(chunk);
            LinkedHashMap<String, DocumentExtractionResponse.UnitDTO> units =
                    new LinkedHashMap<>();
            for (int part = 0; part < halves.size(); part++) {
                mergeUnits(units, extractChunk(
                        systemPrompt,
                        halves.get(part),
                        label + ", parte " + (part + 1) + " de " + halves.size(),
                        schema,
                        chunkIndex).units());
            }
            return new DocumentExtractionResponse(List.copyOf(units.values()));
        }
    }

    private static List<String> splitInHalf(String chunk) {
        int middle = chunk.length() / 2;
        int cut = chunk.lastIndexOf('\n', middle);
        if (cut < middle / 2) {
            cut = chunk.lastIndexOf(' ', middle);
        }
        if (cut < middle / 2) {
            cut = middle;
        }
        return List.of(chunk.substring(0, cut).strip(), chunk.substring(cut).strip());
    }

    private DocumentExtractionResponse parseChunk(String raw, int chunkIndex) {
        try {
            DocumentExtractionResponse response =
                    parseDocumentResponseStrict(raw);
            if (response.units() == null) {
                throw new IncompleteHierarchyException(List.of(
                        "$.units: faltó la lista curricular en el fragmento "
                                + (chunkIndex + 1) + "."));
            }
            if (response.units().isEmpty()) {
                return response;
            }
            List<String> hierarchyErrors = DocumentExtractionSchema.validate(
                    objectMapper.reader()
                            .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                            .with(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                            .readTree(raw));
            if (!hierarchyErrors.isEmpty()) {
                throw new IncompleteHierarchyException(hierarchyErrors);
            }
            return response;
        } catch (JacksonException exception) {
            throw new AiModelClient.InvalidModelResponseException(
                    "El proveedor devolvió JSON inválido en el fragmento "
                            + (chunkIndex + 1) + ".",
                    exception);
        }
    }

    private DocumentExtractionResponse parseDocumentResponseStrict(String raw) {
        try {
            JsonNode tree = objectMapper.reader()
                    .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .readTree(raw);
            if (tree == null || !tree.isObject()) {
                throw new AiModelClient.InvalidModelResponseException(
                        "El proveedor devolvió una jerarquía inválida.");
            }
            if (!tree.properties().stream()
                    .allMatch(property -> "units".equals(property.getKey()))) {
                throw new AiModelClient.InvalidModelResponseException(
                        "El proveedor agregó campos no permitidos.");
            }

            JsonNode unitsNode = tree.get("units");
            if (unitsNode == null || !unitsNode.isArray()) {
                throw new AiModelClient.InvalidModelResponseException(
                        "El proveedor omitió la lista units.");
            }

            List<DocumentExtractionResponse.UnitDTO> units = new ArrayList<>();
            for (JsonNode unitNode : unitsNode) {
                if (!allowedFields(unitNode, "name", "topics")) {
                    throw new AiModelClient.InvalidModelResponseException(
                            "El proveedor agregó campos no permitidos.");
                }
                String unitName = text(unitNode, "name");
                JsonNode topicsNode = unitNode.get("topics");
                if (topicsNode == null || !topicsNode.isArray()) {
                    throw new AiModelClient.InvalidModelResponseException(
                            "La unidad no contiene una lista topics válida.");
                }
                List<DocumentExtractionResponse.TopicDTO> topics = new ArrayList<>();
                for (JsonNode topicNode : topicsNode) {
                    if (!allowedFields(topicNode, "name", "concepts")) {
                        throw new AiModelClient.InvalidModelResponseException(
                                "El proveedor agregó campos no permitidos.");
                    }
                    String topicName = text(topicNode, "name");
                    JsonNode conceptsNode = topicNode.get("concepts");
                    if (conceptsNode == null || !conceptsNode.isArray()) {
                        throw new AiModelClient.InvalidModelResponseException(
                                "El tema no contiene una lista concepts válida.");
                    }
                    List<DocumentExtractionResponse.ConceptDTO> concepts = new ArrayList<>();
                    for (JsonNode conceptNode : conceptsNode) {
                        if (!allowedFields(conceptNode, "name")) {
                            throw new AiModelClient.InvalidModelResponseException(
                                    "El proveedor agregó campos no permitidos.");
                        }
                        concepts.add(new DocumentExtractionResponse.ConceptDTO(
                                text(conceptNode, "name")));
                    }
                    topics.add(new DocumentExtractionResponse.TopicDTO(
                            topicName,
                            List.copyOf(concepts)));
                }
                units.add(new DocumentExtractionResponse.UnitDTO(
                        unitName,
                        List.copyOf(topics)));
            }
            return new DocumentExtractionResponse(List.copyOf(units));
        } catch (JacksonException exception) {
            throw new AiModelClient.InvalidModelResponseException(
                    "El proveedor devolvió JSON inválido.",
                    exception);
        }
    }

    private static boolean allowedFields(JsonNode node, String... allowed) {
        if (node == null || !node.isObject()) {
            return false;
        }
        for (var property : node.properties()) {
            boolean valid = false;
            for (String name : allowed) {
                if (name.equals(property.getKey())) {
                    valid = true;
                    break;
                }
            }
            if (!valid) return false;
        }
        return true;
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node == null ? null : node.get(field);
        return value == null || !value.isTextual() ? "" : value.asText();
    }

    private void mergeUnits(
            LinkedHashMap<String, DocumentExtractionResponse.UnitDTO> target,
            List<DocumentExtractionResponse.UnitDTO> sourceUnits) {
        if (sourceUnits == null) {
            return;
        }
        for (DocumentExtractionResponse.UnitDTO sourceUnit : sourceUnits) {
            if (sourceUnit == null || blank(sourceUnit.name())) {
                continue;
            }
            if (isExcludedNodeName(sourceUnit.name())) {
                continue;
            }
            String unitKey = normalized(sourceUnit.name());
            DocumentExtractionResponse.UnitDTO existing = target.get(unitKey);
            if (existing == null) {
                var cleanedTopics = cleanTopics(sourceUnit.topics());
                if (cleanedTopics.isEmpty()) {
                    continue;
                }
                target.put(unitKey,
                        new DocumentExtractionResponse.UnitDTO(
                                sourceUnit.name(),
                                cleanedTopics));
                existing = target.get(unitKey);
            }

            LinkedHashMap<String, DocumentExtractionResponse.TopicDTO> topics =
                    new LinkedHashMap<>();
            for (DocumentExtractionResponse.TopicDTO topic : existing.topics()) {
                if (!blank(topic.name())) {
                    topics.put(normalized(topic.name()), topic);
                }
            }
            for (DocumentExtractionResponse.TopicDTO sourceTopic : sourceUnit.topics()) {
                if (sourceTopic == null || blank(sourceTopic.name())) {
                    continue;
                }
                if (isExcludedNodeName(sourceTopic.name())) {
                    continue;
                }
                String topicKey = normalized(sourceTopic.name());
                DocumentExtractionResponse.TopicDTO existingTopic =
                        topics.get(topicKey);
                if (existingTopic == null) {
                    topics.put(topicKey,
                            new DocumentExtractionResponse.TopicDTO(
                                    sourceTopic.name(),
                                    cleanConcepts(sourceTopic.concepts())));
                    continue;
                }

                LinkedHashMap<String, DocumentExtractionResponse.ConceptDTO> concepts =
                        new LinkedHashMap<>();
                for (DocumentExtractionResponse.ConceptDTO concept : existingTopic.concepts()) {
                    if (!blank(concept.name())) {
                        concepts.put(normalized(concept.name()), concept);
                    }
                }
                for (DocumentExtractionResponse.ConceptDTO concept : sourceTopic.concepts()) {
                    if (!blank(concept.name())) {
                        if (isExcludedNodeName(concept.name())) {
                            continue;
                        }
                        concepts.putIfAbsent(normalized(concept.name()), concept);
                    }
                }
                topics.put(topicKey,
                        new DocumentExtractionResponse.TopicDTO(
                                existingTopic.name(),
                                List.copyOf(concepts.values())));
            }
            target.put(unitKey,
                    new DocumentExtractionResponse.UnitDTO(
                            existing.name(),
                            List.copyOf(topics.values())));
        }
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }

    private static String normalized(String value) {
        String normalized = java.text.Normalizer.normalize(
                        value.trim(),
                        java.text.Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "")
                .toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9]+", " ")
                .replaceAll("\\s+", " ")
                .trim();
        return normalized;
    }

    private static boolean isExcludedNodeName(String value) {
        String key = normalized(value);
        if (key.isBlank()) return true;
        if (key.matches("(el ?)?(primero|segundo|tercero|cuarto|quinto)")) {
            return true;
        }
        if (ADMINISTRATIVE_SECTIONS.contains(key)) {
            return true;
        }
        if (key.matches(".*(el primer|el segundo|el tercer|el cuarto).*")) {
            return true;
        }
        if (key.contains("sistema de asignacion y transferencia")
                || key.contains("creditos academicos")
                || key.contains("portada")
                || key.contains("bibliografia")
                || key.contains("datos administrativos")
                || key.contains("administracion de asignatura")
                || key.contains("administracion del curso")) {
            return true;
        }
        return false;
    }

    private static List<DocumentExtractionResponse.TopicDTO> cleanTopics(
            List<DocumentExtractionResponse.TopicDTO> topics) {
        if (topics == null) return List.of();
        LinkedHashMap<String, DocumentExtractionResponse.TopicDTO> cleaned =
                new LinkedHashMap<>();
        for (DocumentExtractionResponse.TopicDTO topic : topics) {
            if (topic == null
                    || blank(topic.name())
                    || isExcludedNodeName(topic.name())) {
                continue;
            }
            String key = normalized(topic.name());
            cleaned.putIfAbsent(
                    key,
                    new DocumentExtractionResponse.TopicDTO(
                            topic.name(),
                            cleanConcepts(topic.concepts())));
        }
        return List.copyOf(cleaned.values());
    }

    private static List<DocumentExtractionResponse.ConceptDTO> cleanConcepts(
            List<DocumentExtractionResponse.ConceptDTO> concepts) {
        if (concepts == null) return List.of();
        LinkedHashMap<String, DocumentExtractionResponse.ConceptDTO> cleaned =
                new LinkedHashMap<>();
        for (DocumentExtractionResponse.ConceptDTO concept : concepts) {
            if (concept == null
                    || blank(concept.name())
                    || isExcludedNodeName(concept.name())) {
                continue;
            }
            cleaned.putIfAbsent(normalized(concept.name()), concept);
        }
        return List.copyOf(cleaned.values());
    }

    private void ensureValid(DocumentExtractionResponse result) {
        if (result.units() == null || result.units().isEmpty()) {
            throw new NoUsableHierarchyException(
                    "No se identifico contenido academico utilizable para una materia.");
        }
        if (!validator.validate(result).isEmpty()) {
            throw new AiModelClient.InvalidModelResponseException(
                    "La respuesta del modelo no cumple el esquema de jerarquía curricular.");
        }
    }

    private static boolean isPdf(MultipartFile document) {
        return document != null
                && document.getOriginalFilename() != null
                && document.getOriginalFilename().toLowerCase(Locale.ROOT).endsWith(".pdf");
    }

    public static class NoUsableHierarchyException extends RuntimeException {
        public NoUsableHierarchyException(String message) {
            super(message);
        }
    }

    public static class IncompleteHierarchyException extends RuntimeException {
        private final List<String> validationErrors;

        public IncompleteHierarchyException(List<String> validationErrors) {
            super("La jerarquia extraida esta incompleta.");
            this.validationErrors = List.copyOf(validationErrors);
        }

        public List<String> getValidationErrors() {
            return validationErrors;
        }
    }
}
