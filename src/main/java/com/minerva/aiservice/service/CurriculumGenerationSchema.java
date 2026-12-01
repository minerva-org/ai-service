package com.minerva.aiservice.service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import tools.jackson.databind.JsonNode;

final class CurriculumGenerationSchema {

    private CurriculumGenerationSchema() {
    }

    static final List<String> JUDGMENT_TYPES =
            List.of("definicion", "informacion_relevante", "ninguna");

    static Map<String, Object> schema() {
        return Map.of(
                "type", "object",
                "properties", Map.of(
                        "tipo", Map.of(
                                "type", "string",
                                "enum", JUDGMENT_TYPES),
                        "candidato", Map.of("type", "integer"),
                        "texto", Map.of("type", "string")),
                "required", List.of("tipo", "candidato", "texto"),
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

    static List<String> validate(JsonNode judgment) {
        List<String> errors = new ArrayList<>();
        if (judgment == null || !judgment.isObject()) {
            errors.add("$.juicio: se esperaba un objeto.");
            return errors;
        }
        JsonNode tipo = judgment.get("tipo");
        if (tipo == null || !tipo.isString()
                || !JUDGMENT_TYPES.contains(tipo.asString())) {
            errors.add("$.juicio.tipo: debe ser definicion, informacion_relevante o ninguna.");
        }
        JsonNode candidato = judgment.get("candidato");
        if (candidato == null || !candidato.isIntegralNumber()
                || candidato.asInt() < 0) {
            errors.add("$.juicio.candidato: se esperaba un entero no negativo.");
        }
        JsonNode texto = judgment.get("texto");
        if (texto == null || !texto.isString()) {
            errors.add("$.juicio.texto: se esperaba texto.");
        }
        return List.copyOf(errors);
    }
}
