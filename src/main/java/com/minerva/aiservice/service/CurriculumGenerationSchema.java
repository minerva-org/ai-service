package com.minerva.aiservice.service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import tools.jackson.databind.JsonNode;

final class CurriculumGenerationSchema {

    private CurriculumGenerationSchema() {
    }

    static Map<String, Object> schema() {
        Map<String, Object> contentItem = Map.of(
                "type", "string",
                "minLength", 1);

        return Map.of(
                "type", "object",
                "properties", Map.of(
                        "relevante", Map.of("type", "boolean"),
                        "contenido", Map.of(
                                "type", "array",
                                "items", contentItem,
                                "maxItems", 1)),
                "required", List.of("relevante", "contenido"),
                "additionalProperties", false);
    }

    static List<String> validateTree(JsonNode tree) {
        List<String> errors = new ArrayList<>();
        validateTreeNode(tree, "$.arbol", errors);
        return List.copyOf(errors);
    }

    private static void validateTreeNode(
            JsonNode node,
            String path,
            List<String> errors) {
        if (node == null || !node.isObject()) {
            errors.add(path + ": se esperaba un objeto.");
            return;
        }
        JsonNode tipo = node.get("tipo");
        if (tipo == null || !tipo.isString() || tipo.asString().isBlank()) {
            errors.add(path + ".tipo: se requiere texto no vacio.");
        }
        JsonNode nombre = node.get("nombre");
        if (nombre == null || !nombre.isString() || nombre.asString().isBlank()) {
            errors.add(path + ".nombre: se requiere texto no vacio.");
        }
        JsonNode hijos = node.get("hijos");
        if (hijos != null && !hijos.isArray()) {
            errors.add(path + ".hijos: se esperaba una lista.");
        } else if (hijos != null) {
            for (int i = 0; i < hijos.size(); i++) {
                validateTreeNode(hijos.get(i),
                        path + ".hijos[" + i + "]",
                        errors);
            }
        }
    }

    static List<String> validate(JsonNode operations) {
        List<String> errors = new ArrayList<>();
        if (operations == null || !operations.isObject()) {
            errors.add("$.juicio: se esperaba un objeto.");
            return errors;
        }
        JsonNode relevante = operations.get("relevante");
        if (relevante == null || !relevante.isBoolean()) {
            errors.add("$.juicio.relevante: se esperaba un booleano.");
        }
        JsonNode contenido = operations.get("contenido");
        if (contenido == null || !contenido.isArray()) {
            errors.add("$.juicio.contenido: se esperaba una lista.");
        } else if (contenido.size() > 1) {
            errors.add("$.juicio.contenido: máximo 1 descripcion.");
        } else {
            for (int i = 0; i < contenido.size(); i++) {
                JsonNode description = contenido.get(i);
                if (description == null || !description.isTextual()
                        || description.asText().isBlank()) {
                    errors.add("$.juicio.contenido[" + i
                            + "]: se esperaba texto no vacio.");
                }
            }
        }
        return List.copyOf(errors);
    }

    private static void requireText(
            JsonNode object,
            String field,
            String path,
            List<String> errors) {
        JsonNode value = object.get(field);
        if (value == null || !value.isString() || value.asString().isBlank()) {
            errors.add(path + "." + field + ": se requiere texto no vacio.");
        }
    }
}
