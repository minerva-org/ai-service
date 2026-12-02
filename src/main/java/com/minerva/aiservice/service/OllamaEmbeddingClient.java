package com.minerva.aiservice.service;

import java.net.http.HttpClient;
import java.util.List;
import java.util.Map;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import com.minerva.aiservice.config.AiServiceProperties;

@Service
@ConditionalOnProperty(name = "ai.provider", havingValue = "ollama")
public class OllamaEmbeddingClient implements EmbeddingClient {
    private final String model;
    private final RestClient restClient;

    public OllamaEmbeddingClient(
            AiServiceProperties properties,
            @Value("${ai.ollama.embedding-model:nomic-embed-text}") String model) {
        this.model = model;
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder()
                        .connectTimeout(java.time.Duration.ofSeconds(10))
                        .build());
        requestFactory.setReadTimeout(properties.ollama().timeout());
        this.restClient = RestClient.builder()
                .baseUrl(properties.ollama().baseUrl())
                .requestFactory(requestFactory)
                .build();
    }

    @Override
    public String model() {
        return model;
    }

    @Override
    public List<List<Double>> embed(List<String> texts) {
        if (texts == null || texts.isEmpty()) {
            return List.of();
        }
        try {
            OllamaEmbeddingResponse response = restClient.post()
                    .uri("/api/embed")
                    .body(Map.of(
                            "model", model,
                            "input", texts))
                    .retrieve()
                    .body(OllamaEmbeddingResponse.class);
            if (response == null
                    || response.embeddings() == null
                    || response.embeddings().size() != texts.size()) {
                throw new InvalidEmbeddingResponseException(
                        "Ollama devolvió una cantidad de embeddings inválida.");
            }
            if (response.embeddings().stream().anyMatch(
                    embedding -> embedding == null || embedding.isEmpty())) {
                throw new InvalidEmbeddingResponseException(
                        "Ollama devolvió un embedding vacío.");
            }
            return response.embeddings();
        } catch (RestClientException exception) {
            TaskCancellation.throwIfCancelled();
            throw new AiModelClient.ProviderUnavailableException(
                    "Ollama no está disponible para generar embeddings.",
                    exception);
        }
    }

    private record OllamaEmbeddingResponse(List<List<Double>> embeddings) {
    }

    public static class InvalidEmbeddingResponseException
            extends AiModelClient.InvalidModelResponseException {
        public InvalidEmbeddingResponseException(String message) {
            super(message);
        }
    }
}
