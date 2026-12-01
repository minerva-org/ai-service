package com.minerva.aiservice.service;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.UUID;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

final class CurriculumContentMerger {
    private final ObjectMapper objectMapper;

    CurriculumContentMerger(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    record MergeResult(
            JsonNode arbol,
            int contenidosAgregados) {
    }

    MergeResult addConceptContents(
            JsonNode original,
            List<CurriculumConceptUpdate> updates) {
        ObjectNode merged =
                (ObjectNode) objectMapper.valueToTree(original);
        int total = 0;
        for (CurriculumConceptUpdate update : updates) {
            JsonNode concept = findById(merged, update.conceptId());
            if (concept == null
                    || !"concepto".equalsIgnoreCase(text(concept, "tipo"))) {
                continue;
            }
            for (String description : update.descriptions()) {
                if (CurriculumTextPolicy.isInstructionOrQuestion(
                        description)) {
                    continue;
                }
                if (addDescription((ObjectNode) concept, description)) {
                    total++;
                }
            }
        }
        return new MergeResult(merged, total);
    }

    private boolean addDescription(
            ObjectNode concept,
            String description) {
        ArrayNode content = concept.get("contenido") instanceof ArrayNode array
                ? array
                : concept.putArray("contenido");
        String normalizedDescription =
                CurriculumTextPolicy.normalizeName(description);
        for (JsonNode item : content) {
            if (normalizedDescription.equals(
                    CurriculumTextPolicy.normalizeName(
                            text(item, "descripcion")))) {
                return false;
            }
        }
        ObjectNode item = objectMapper.createObjectNode();
        item.put("id", "TEMP-" + UUID.randomUUID());
        item.put("descripcion", description);
        item.put("origen", "ia");
        item.put("revisionEstado", "pendiente_revision");
        content.add(item);
        concept.put("revisionEstado", "modificado");
        concept.put("estadoConcepto", "con_contenido");
        concept.put("dirty", true);
        return true;
    }

    private JsonNode findById(JsonNode node, String id) {
        if (node == null || id == null || id.isBlank()) {
            return null;
        }
        if (id.equals(text(node, "id"))) {
            return node;
        }
        JsonNode children = node.get("hijos");
        if (children != null && children.isArray()) {
            for (JsonNode child : children) {
                JsonNode found = findById(child, id);
                if (found != null) {
                    return found;
                }
            }
        }
        return null;
    }

    private String text(JsonNode node, String field) {
        if (node == null || !node.isObject()) {
            return "";
        }
        JsonNode value = node.get(field);
        return value != null && value.isString()
                ? value.asString().trim()
                : "";
    }

    record CurriculumConceptUpdate(
            String conceptId,
            List<String> descriptions) {
    }
}
