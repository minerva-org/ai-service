package com.minerva.aiservice.service;

import java.util.ArrayList;
import java.util.List;

import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import com.minerva.aiservice.dto.RagDocumentIngestionResponse;

import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class DocumentRagService {
    static final int CHUNK_SIZE = 1000;
    static final int CHUNK_OVERLAP = 100;
    private static final int BATCH_SIZE = 32;

    private final DocumentTextExtractor documentTextExtractor;
    private final EmbeddingClient embeddingClient;

    public RagDocumentIngestionResponse ingest(MultipartFile file) {
        String text = documentTextExtractor.extractForRag(file);
        List<String> chunks = chunk(text);
        List<RagDocumentIngestionResponse.Chunk> embedded = new ArrayList<>(chunks.size());
        for (int from = 0; from < chunks.size(); from += BATCH_SIZE) {
            int to = Math.min(from + BATCH_SIZE, chunks.size());
            List<String> batch = chunks.subList(from, to);
            List<List<Double>> embeddings = embeddingClient.embed(batch);
            for (int index = 0; index < batch.size(); index++) {
                int chunkIndex = from + index;
                embedded.add(new RagDocumentIngestionResponse.Chunk(
                        chunkIndex,
                        batch.get(index),
                        embeddings.get(index)));
            }
        }
        return new RagDocumentIngestionResponse(
                embeddingClient.model(),
                text.length(),
                List.copyOf(embedded));
    }

    static List<String> chunk(String text) {
        if (text == null || text.isBlank()) {
            return List.of();
        }

        List<String> result = new ArrayList<>();
        return TextChunker.chunk(text, CHUNK_SIZE, CHUNK_OVERLAP);
    }
}
