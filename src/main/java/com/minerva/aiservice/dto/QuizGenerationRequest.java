package com.minerva.aiservice.dto;

import java.util.List;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;

public record QuizGenerationRequest(
        @NotBlank @Size(max = 10_000) String prompt,
        @NotEmpty @Size(max = 300) List<@Valid ConceptInput> concepts,
        @Size(max = 20) List<@Valid ContextInput> context) {

    public QuizGenerationRequest {
        concepts = concepts == null ? List.of() : List.copyOf(concepts);
        context = context == null ? List.of() : List.copyOf(context);
    }

    public QuizGenerationRequest(
            String prompt,
            List<ConceptInput> concepts) {
        this(prompt, concepts, List.of());
    }

    /**
     * Concepto del currículo con su ubicación. Los conceptos llegan en el orden
     * del árbol (unidad → tema → concepto); también se incluyen los que no
     * tienen contenido para poder avisar que faltan.
     */
    public record ConceptInput(
            @NotBlank String id,
            @NotBlank String name,
            @Valid List<ContentInput> content,
            String temaId,
            String temaNombre,
            Integer temaNumero,
            String unidadId,
            String unidadNombre,
            Integer unidadNumero) {

        public ConceptInput {
            content = content == null ? List.of() : List.copyOf(content);
            temaNombre = temaNombre == null ? "" : temaNombre;
            unidadNombre = unidadNombre == null ? "" : unidadNombre;
        }

        public ConceptInput(String id, String name, List<ContentInput> content) {
            this(id, name, content, "", "", null, "", "", null);
        }

        public boolean hasContent() {
            return content.stream().anyMatch(item ->
                    item != null && item.description() != null
                            && !item.description().isBlank());
        }

        public String temaKey() {
            return temaId == null || temaId.isBlank()
                    ? "tema:" + unidadKey() + ":" + temaNombre
                    : temaId;
        }

        public String unidadKey() {
            if (unidadId != null && !unidadId.isBlank()) {
                return unidadId;
            }
            return "unidad:" + (unidadNumero == null ? "" : unidadNumero)
                    + ":" + unidadNombre;
        }

        /** "Unidad 2 › Pilas › Push", omitiendo lo que no se conoce. */
        public String ubicacion() {
            StringBuilder builder = new StringBuilder();
            if (unidadNumero != null) {
                builder.append("Unidad ").append(unidadNumero);
            } else if (!unidadNombre.isBlank()) {
                builder.append(unidadNombre);
            }
            if (!temaNombre.isBlank()) {
                if (!builder.isEmpty()) {
                    builder.append(" › ");
                }
                builder.append(temaNombre);
            }
            if (!builder.isEmpty()) {
                builder.append(" › ");
            }
            return builder.append(name).toString();
        }
    }

    public record ContentInput(@NotBlank String description) {
    }

    public record ContextInput(
            @NotBlank String source,
            @NotBlank String text) {
    }
}
