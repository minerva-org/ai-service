package com.minerva.aiservice.dto;

import java.util.List;

public record RagDocumentIngestionResponse(
        String model,
        int characterCount,
        List<Chunk> chunks) {

    public record Chunk(
            int index,
            String text,
            List<Double> embedding) {
    }
}
