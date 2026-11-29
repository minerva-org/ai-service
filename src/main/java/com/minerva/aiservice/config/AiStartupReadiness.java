package com.minerva.aiservice.config;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import com.minerva.aiservice.service.AiModelClient;
import com.minerva.aiservice.service.EmbeddingClient;

import lombok.RequiredArgsConstructor;

@Component
@Profile("!test")
@RequiredArgsConstructor
public class AiStartupReadiness implements ApplicationRunner {
    private final AiModelClient aiModelClient;
    private final EmbeddingClient embeddingClient;

    @Override
    public void run(ApplicationArguments args) {
        if (!aiModelClient.isConfiguredModelAvailable()) {
            throw new IllegalStateException(
                    "AI-Service no puede comunicarse con "
                            + aiModelClient.provider()
                            + " chat.");
        }
        var embeddings = embeddingClient.embed(
                java.util.List.of("startup connection test"));
        if (embeddings.isEmpty()
                || embeddings.getFirst().isEmpty()) {
            throw new IllegalStateException(
                    "AI-Service no puede comunicarse con "
                            + embeddingClient.model()
                            + " embeddings.");
        }
    }
}
