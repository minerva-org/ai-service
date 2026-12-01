package com.minerva.aiservice.dto;

import java.util.ArrayList;
import java.util.List;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import tools.jackson.databind.JsonNode;

public record CurriculumGenerationRequest(
        @NotBlank String grupoId,
        @NotNull JsonNode arbol,
        @NotBlank String materiaNombre,
        @NotNull List<@Valid FuenteNueva> fuentes,
        @NotNull List<@Valid FuenteProcesada> fuentesProcesadas,
        @NotBlank String modoFusion,
        @NotNull List<@Valid CorrelacionRag> correlacionesRag) {

    public CurriculumGenerationRequest {
        materiaNombre = materiaNombre == null || materiaNombre.isBlank()
                ? materiaName(arbol)
                : materiaNombre.trim();
        fuentes = fuentes == null ? new ArrayList<>() : List.copyOf(fuentes);
        fuentesProcesadas = fuentesProcesadas == null ? new ArrayList<>() : List.copyOf(fuentesProcesadas);
        modoFusion = modoFusion == null || modoFusion.isBlank() ? "conservadora" : modoFusion.trim();
        correlacionesRag = correlacionesRag == null ? new ArrayList<>() : List.copyOf(correlacionesRag);
    }

    private static String materiaName(JsonNode arbol) {
        if (arbol == null || !arbol.isObject()) {
            return "";
        }
        JsonNode nombre = arbol.get("nombre");
        return nombre != null && nombre.isString()
                ? nombre.asString().trim()
                : "";
    }

    public record FuenteNueva(
            @NotBlank String documentoId,
            @NotBlank String checksumSha256,
            @NotBlank String nombre) {
    }

    public record FuenteProcesada(
            @NotBlank String documentoId,
            @NotBlank String checksumSha256) {
    }

    public record CorrelacionRag(
            @NotBlank String nodoId,
            @NotBlank String documentoId,
            @NotBlank String documentoNombre,
            int indiceFragmento,
            @NotBlank String texto,
            String textoAnterior,
            String textoPosterior,
            double distancia,
            String origen) {
    }
}
