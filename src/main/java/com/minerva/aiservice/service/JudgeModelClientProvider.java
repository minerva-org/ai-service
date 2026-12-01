package com.minerva.aiservice.service;

import java.util.List;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Elige el cliente que actúa como juez de los conceptos según
 * {@code ai.judge-provider}. Falla al arrancar si ese proveedor no está
 * cargado, en vez de usar otro modelo en silencio.
 */
@Component
public class JudgeModelClientProvider {
    private final AiModelClient judgeClient;

    public JudgeModelClientProvider(
            List<AiModelClient> modelClients,
            @Value("${ai.judge-provider:${ai.chat-provider:llama-cpp}}")
            String judgeProvider) {
        this.judgeClient = modelClients.stream()
                .filter(client -> judgeProvider.equals(client.provider()))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException(
                        "AI_JUDGE_PROVIDER=" + judgeProvider
                                + " no está disponible. Proveedores cargados: "
                                + modelClients.stream()
                                        .map(AiModelClient::provider)
                                        .toList()));
    }

    public AiModelClient get() {
        return judgeClient;
    }
}
