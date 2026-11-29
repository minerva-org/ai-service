package com.minerva.aiservice.controller;

import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import com.minerva.aiservice.dto.RagDocumentIngestionResponse;
import com.minerva.aiservice.dto.RagEmbeddingRequest;
import com.minerva.aiservice.dto.RagEmbeddingResponse;
import com.minerva.aiservice.service.EmbeddingClient;
import com.minerva.aiservice.service.DocumentRagService;

import lombok.RequiredArgsConstructor;
import jakarta.validation.Valid;

@RestController
@RequestMapping("/v1/rag")
@RequiredArgsConstructor
public class RagController {
    private final DocumentRagService documentRagService;
    private final EmbeddingClient embeddingClient;

    @PostMapping(value = "/documents/ingest", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<RagDocumentIngestionResponse> ingest(
            @RequestPart("file") MultipartFile file) {
        return ResponseEntity.ok(documentRagService.ingest(file));
    }

    @PostMapping("/embeddings")
    public ResponseEntity<RagEmbeddingResponse> embeddings(
            @Valid @RequestBody RagEmbeddingRequest request) {
        return ResponseEntity.ok(new RagEmbeddingResponse(
                embeddingClient.model(),
                embeddingClient.embed(request.texts())));
    }
}
