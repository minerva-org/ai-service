package com.minerva.aiservice.service;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Primary;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import tools.jackson.databind.JsonNode;

@Service
@ConditionalOnProperty(name = "ai.provider", havingValue = "llama-cpp")
@Primary
public class LlamaCppEmbeddingClient implements EmbeddingClient {
    private static final Logger LOGGER =
            Logger.getLogger(LlamaCppEmbeddingClient.class.getName());
    private final RestClient restClient;
    private final String model;

    public LlamaCppEmbeddingClient(
            @Value("${ai.llamacpp.embedding-base-url}") String baseUrl,
            @Value("${ai.llamacpp.embedding-model:embeddinggemma}") String model,
            @Value("${ai.llamacpp.timeout:180s}") Duration timeout) {
        this.model = model;
        JdkClientHttpRequestFactory requestFactory =
                new JdkClientHttpRequestFactory(
                        HttpClient.newBuilder()
                                .connectTimeout(Duration.ofSeconds(10))
                                .build());
        requestFactory.setReadTimeout(timeout);
        this.restClient = RestClient.builder()
                .baseUrl(baseUrl)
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
            long startedAt = System.nanoTime();
            LOGGER.log(Level.INFO,
                    "LLAMA_CPP_EMBEDDINGS_SOLICITUD: modelo={0}, textos={1}",
                    new Object[]{model, texts.size()});
            JsonNode response = restClient.post()
                    .uri("/embeddings")
                    .body(Map.of("model", model, "input", texts))
                    .retrieve()
                    .body(JsonNode.class);
            JsonNode data = response == null ? null : response.path("data");
            if (data == null || !data.isArray() || data.size() != texts.size()) {
                throw new AiModelClient.InvalidModelResponseException(
                        "LlamaCppEmbeddings devolvió una cantidad inválida de vectores.");
            }

            List<List<Double>> embeddings = new ArrayList<>(data.size());
            for (JsonNode item : data) {
                JsonNode vector = item.path("embedding");
                if (!vector.isArray() || vector.isEmpty()) {
                    throw new AiModelClient.InvalidModelResponseException(
                            "LlamaCppEmbeddings devolvió un vector vacío.");
                }
                List<Double> values = new ArrayList<>(vector.size());
                vector.forEach(value -> values.add(value.asDouble()));
                embeddings.add(List.copyOf(values));
            }
            LOGGER.log(Level.INFO,
                    "LLAMA_CPP_EMBEDDINGS_RESPUESTA: modelo={0}, vectores={1}, dimensiones={2}, duracionMs={3}",
                    new Object[]{model,
                            embeddings.size(),
                            embeddings.isEmpty() ? 0 : embeddings.getFirst().size(),
                            (System.nanoTime() - startedAt) / 1_000_000});
            return List.copyOf(embeddings);
        } catch (RestClientException exception) {
            TaskCancellation.throwIfCancelled();
            LOGGER.log(Level.SEVERE,
                    "LLAMA_CPP_EMBEDDINGS_ERROR: modelo={0}, detalle={1}",
                    new Object[]{model, exception.getMessage()});
            throw new AiModelClient.ProviderUnavailableException(
                    "LlamaCppEmbeddings no está disponible.",
                    exception);
        }
    }
}
