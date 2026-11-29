package com.minerva.aiservice.dto;

import java.util.List;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;

public record RagEmbeddingRequest(
        @NotEmpty @Size(max = 32) List<@Valid @NotBlank String> texts) {
}
