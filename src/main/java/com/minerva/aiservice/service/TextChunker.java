package com.minerva.aiservice.service;

import java.util.ArrayList;
import java.util.List;

public final class TextChunker {
    private TextChunker() {
    }

    public static List<String> chunk(
            String text,
            int maxChars,
            int overlapChars) {
        if (text == null || text.isBlank()) {
            return List.of();
        }
        if (maxChars <= 0) {
            throw new IllegalArgumentException("maxChars debe ser positivo.");
        }
        if (overlapChars < 0 || overlapChars >= maxChars) {
            throw new IllegalArgumentException(
                    "overlapChars debe ser menor que maxChars.");
        }

        List<String> result = new ArrayList<>();
        int position = 0;
        while (position < text.length()) {
            int length = Math.min(maxChars, text.length() - position);
            if (position + length < text.length()) {
                int window = Math.min(length, Math.max(50, maxChars / 4));
                int boundaryStart = position + length - window;
                int boundary = text.lastIndexOf('\n', position + length - 1);
                if (boundary < boundaryStart) {
                    boundary = text.lastIndexOf(' ', position + length - 1);
                }
                if (boundary > position && boundary >= boundaryStart) {
                    length = boundary - position + 1;
                }
            }

            String chunk = text.substring(position, position + length).strip();
            if (!chunk.isEmpty()) {
                result.add(chunk);
            }
            if (position + length >= text.length()) {
                break;
            }
            position += Math.max(1, length - overlapChars);
        }
        return List.copyOf(result);
    }
}
