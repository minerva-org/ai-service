package com.minerva.aiservice.dto;

import java.util.List;

public record RagEmbeddingResponse(
        String model,
        List<List<Double>> embeddings) {
}
