package com.minerva.aiservice.dto;

import java.util.List;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;

public record QuizGenerationRequest(
        @NotBlank @Size(max = 10_000) String prompt,
        @NotEmpty @Size(max = 100) List<@Valid ConceptInput> concepts,
        @Size(max = 20) List<@Valid ContextInput> context) {

    public QuizGenerationRequest(
            String prompt,
            List<ConceptInput> concepts) {
        this(prompt, concepts, List.of());
    }

    public record ConceptInput(
            @NotBlank String id,
            @NotBlank String name,
            @Valid List<ContentInput> content) {
    }

    public record ContentInput(@NotBlank String description) {
    }

    public record ContextInput(
            @NotBlank String source,
            @NotBlank String text) {
    }
}
