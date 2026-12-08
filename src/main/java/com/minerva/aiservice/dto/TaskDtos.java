package com.minerva.aiservice.dto;

import java.util.List;

import tools.jackson.databind.JsonNode;

public final class TaskDtos {
    private TaskDtos() {
    }

    public record CreateRequest(
            String tipo,
            JsonNode datos) {
    }

    public record CreateResponse(
            String tareaId) {
    }

    public record StatusResponse(
            String tareaId,
            String tipo,
            String estado,
            String progreso,
            JsonNode resultado,
            String error,
            Avance avance) {

        public StatusResponse(
                String tareaId,
                String tipo,
                String estado,
                String progreso,
                JsonNode resultado,
                String error) {
            this(tareaId, tipo, estado, progreso, resultado, error, null);
        }
    }

    /**
     * Avance estructurado de una tarea por etapas. {@code actual}/{@code total}
     * son nulos cuando la etapa no se puede medir.
     */
    public record Avance(
            String etapa,
            Integer actual,
            Integer total,
            List<String> advertencias) {

        public Avance {
            advertencias = advertencias == null ? List.of() : List.copyOf(advertencias);
        }
    }
}
