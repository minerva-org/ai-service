package com.minerva.aiservice.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;

class DocumentRagServiceTest {

    private final DocumentTextExtractor extractor = mock(DocumentTextExtractor.class);
    private final EmbeddingClient embeddings = mock(EmbeddingClient.class);
    private final DocumentRagService service =
            new DocumentRagService(extractor, embeddings);

    @Test
    void createsOverlappingChunksAndEmbedsEveryChunk() {
        String text = "a".repeat(DocumentRagService.CHUNK_SIZE)
                + " fin de prueba";
        when(extractor.extractForRag(any())).thenReturn(text);
        when(embeddings.model()).thenReturn("nomic-embed-text");
        when(embeddings.embed(any())).thenAnswer(invocation -> {
            List<String> chunks = invocation.getArgument(0);
            return chunks.stream().map(chunk -> List.of((double) chunk.length())).toList();
        });

        var response = service.ingest(new MockMultipartFile(
                "file", "fuente.pdf", "application/pdf", new byte[]{1}));

        assertEquals(text.length(), response.characterCount());
        assertEquals(2, response.chunks().size());
        assertEquals(0, response.chunks().get(0).index());
        assertEquals(1, response.chunks().get(1).index());
        assertFalse(response.chunks().get(1).text().isBlank());
    }

    @Test
    void chunkPrefersWordBoundaryInsideOverlapWindow() {
        String text = "x".repeat(900) + " " + "y".repeat(300);

        var chunks = DocumentRagService.chunk(text);

        assertEquals(2, chunks.size());
        // El primer corte respeta el límite de palabra: no parte la secuencia de "y"
        assertEquals("x".repeat(900), chunks.get(0));
    }

    @Test
    void chunksStayBelowEmbeddingPhysicalBatchLimit() {
        String text = "palabra ".repeat(1000);

        var chunks = DocumentRagService.chunk(text);

        assertFalse(chunks.isEmpty());
        assertFalse(chunks.stream().anyMatch(chunk -> chunk.length() > DocumentRagService.CHUNK_SIZE));
    }
}
