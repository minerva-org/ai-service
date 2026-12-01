package com.minerva.aiservice.config;

import java.util.List;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import com.minerva.aiservice.service.AiModelClient;
import com.minerva.aiservice.service.EmbeddingClient;
import com.minerva.aiservice.service.JudgeModelClientProvider;

import lombok.RequiredArgsConstructor;

@Component
@Profile("!test")
@RequiredArgsConstructor
public class AiStartupReadiness implements ApplicationRunner {
    private static final Logger LOGGER =
            Logger.getLogger(AiStartupReadiness.class.getName());
    private final AiModelClient aiModelClient;
    private final JudgeModelClientProvider judgeModelClientProvider;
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
                List.of("startup connection test"));
        if (embeddings.isEmpty()
                || embeddings.getFirst().isEmpty()) {
            throw new IllegalStateException(
                    "AI-Service no puede comunicarse con "
                            + embeddingClient.model()
                            + " embeddings.");
        }
        AiModelClient judgeClient = judgeModelClientProvider.get();
        if (!judgeClient.isConfiguredModelAvailable()) {
            throw new IllegalStateException(
                    "AI-Service no puede comunicarse con "
                            + judgeClient.provider()
                            + " judge.");
        }
        LOGGER.log(Level.INFO,
                "AI_SERVICE_JUDGE: proveedor={0}, modelo={1}",
                new Object[]{judgeClient.provider(), judgeClient.model()});
    }
}
