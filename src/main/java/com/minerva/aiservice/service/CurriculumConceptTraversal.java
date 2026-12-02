package com.minerva.aiservice.service;

import java.util.ArrayList;
import java.util.List;

import tools.jackson.databind.JsonNode;

final class CurriculumConceptTraversal {
    private CurriculumConceptTraversal() {
    }

    static List<CurriculumConcept> collect(JsonNode root) {
        List<CurriculumConcept> concepts = new ArrayList<>();
        collect(root, "", concepts);
        return List.copyOf(concepts);
    }

    private static void collect(
            JsonNode node,
            String parentPath,
            List<CurriculumConcept> concepts) {
        if (node == null || !node.isObject()) {
            return;
        }
        String id = text(node, "id");
        String name = text(node, "nombre");
        String type = text(node, "tipo");
        String path = parentPath.isBlank()
                ? name
                : parentPath + " > " + name;
        if ("concepto".equalsIgnoreCase(type)
                && !id.isBlank()
                && !name.isBlank()) {
            concepts.add(new CurriculumConcept(
                    id, name, path, existingContent(node)));
        }
        JsonNode children = node.get("hijos");
        if (children != null && children.isArray()) {
            for (JsonNode child : children) {
                collect(child, path, concepts);
            }
        }
    }

    private static List<String> existingContent(JsonNode concept) {
        JsonNode content = concept.get("contenido");
        if (content == null || !content.isArray()) {
            return List.of();
        }
        List<String> descriptions = new ArrayList<>();
        for (JsonNode item : content) {
            String description = text(item, "descripcion");
            if (!description.isBlank()) {
                descriptions.add(description);
            }
        }
        return List.copyOf(descriptions);
    }

    private static String text(JsonNode node, String field) {
        if (node == null || !node.isObject()) {
            return "";
        }
        JsonNode value = node.get(field);
        return value != null && value.isString()
                ? value.asString().trim()
                : "";
    }
}
