package com.minerva.aiservice.dto;

import java.util.List;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;

public record QuizGenerationResponse(
        @NotEmpty List<@Valid QuestionDTO> questions,
        Resumen resumen) {

    public QuizGenerationResponse(List<QuestionDTO> questions) {
        this(questions, null);
    }

    public record QuestionDTO(
            @NotBlank String conceptId,
            @NotBlank String conceptName,
            @NotBlank String question,
            @NotBlank String evidence,
            @NotEmpty List<@Valid OptionDTO> options) {
    }

    public record OptionDTO(@NotBlank String text, boolean isCorrect) {
    }

    /** Cómo se interpretó la solicitud y qué tanto se cumplió. */
    public record Resumen(
            int solicitadas,
            int planificadas,
            int generadas,
            boolean limiteAplicado,
            List<String> advertencias,
            List<Distribucion> distribucion) {
    }

    public record Distribucion(
            Integer unidadNumero,
            String unidad,
            String tema,
            String conceptId,
            String concepto,
            int planificadas,
            int generadas) {
    }
}
