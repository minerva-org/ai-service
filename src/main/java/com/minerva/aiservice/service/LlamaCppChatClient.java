package com.minerva.aiservice.service;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Primary;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Service
@ConditionalOnProperty(name = "ai.chat-provider", havingValue = "llama-cpp")
@Primary
public class LlamaCppChatClient implements AiModelClient {
    private static final Logger LOGGER =
            Logger.getLogger(LlamaCppChatClient.class.getName());
    private final RestClient restClient;
    private final String serverRoot;
    private volatile java.util.OptionalInt slots = java.util.OptionalInt.empty();
    private final ObjectMapper objectMapper;
    private final String model;
    private final int maxOutputTokens;

    public LlamaCppChatClient(
            ObjectMapper objectMapper,
            @Value("${ai.llamacpp.chat-base-url}") String baseUrl,
            @Value("${ai.llamacpp.chat-model:gemma-chat}") String model,
            @Value("${ai.llamacpp.timeout:180s}") Duration timeout,
            @Value("${ai.llamacpp.max-output-tokens:4096}") int maxOutputTokens) {
        this.objectMapper = objectMapper;
        this.model = model;
        if (maxOutputTokens <= 0) {
            throw new IllegalArgumentException(
                    "ai.llamacpp.max-output-tokens debe ser positivo.");
        }
        this.maxOutputTokens = maxOutputTokens;
        this.serverRoot = baseUrl.replaceAll("/+v1/*$", "");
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
    public String provider() {
        return "llama-cpp";
    }

    @Override
    public String model() {
        return model;
    }

    @Override
    public boolean isConfiguredModelAvailable() {
        try {
            JsonNode response = restClient.get()
                    .uri("/models")
                    .retrieve()
                    .body(JsonNode.class);
            return response != null
                    && response.path("data").isArray();
        } catch (RestClientException exception) {
            TaskCancellation.throwIfCancelled();
            throw new ProviderUnavailableException(
                    "LlamaCppChat no está disponible.",
                    exception);
        }
    }

    /** Slots de llama-server (--parallel); se guardan al primer acierto. */
    @Override
    public java.util.OptionalInt maxConcurrentRequests() {
        java.util.OptionalInt known = slots;
        if (known.isPresent()) {
            return known;
        }
        try {
            JsonNode props = restClient.get()
                    .uri(java.net.URI.create(serverRoot + "/props"))
                    .retrieve()
                    .body(JsonNode.class);
            int total = props == null ? 0 : props.path("total_slots").asInt(0);
            if (total > 0) {
                slots = java.util.OptionalInt.of(total);
            }
        } catch (RestClientException exception) {
            LOGGER.log(Level.WARNING,
                    "LLAMA_CPP_SLOTS_NO_DISPONIBLES: detalle={0}",
                    exception.getMessage());
        }
        return slots;
    }

    @Override
    public <T> T generateJson(
            String systemPrompt,
            String userPrompt,
            Class<T> responseType) {
        String content = generate(systemPrompt, userPrompt, null);
        try {
            return objectMapper.readValue(content, responseType);
        } catch (JacksonException exception) {
            throw new InvalidModelResponseException(
                    "LlamaCppChat devolvió JSON inválido.",
                    exception);
        }
    }

    @Override
    public String generateStructured(
            String systemPrompt,
            String userPrompt,
            Map<String, Object> schema) {
        Map<String, Object> format = Map.of(
                "type", "json_schema",
                "json_schema", Map.of(
                        "name", "minerva_response",
                        "strict", true,
                        "schema", schema));
        return generate(systemPrompt, userPrompt, format);
    }

    private String generate(
            String systemPrompt,
            String userPrompt,
            Object responseFormat) {
        Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("model", model);
        body.put("messages", List.of(
                Map.of("role", "system", "content", systemPrompt),
                Map.of("role", "user", "content", userPrompt)));
        body.put("stream", false);
        body.put("temperature", 0.1);
        body.put("max_tokens", maxOutputTokens);
        // Gemma 4 y otros modelos con razonamiento gastan max_tokens "pensando" antes del JSON.
        body.put("chat_template_kwargs", Map.of("enable_thinking", false));
        if (responseFormat != null) {
            body.put("response_format", responseFormat);
        }

        try {
            long startedAt = System.nanoTime();
            LOGGER.log(Level.INFO,
                    "LLAMA_CPP_CHAT_SOLICITUD: modelo={0}, promptChars={1}, systemChars={2}",
                    new Object[]{model, userPrompt.length(), systemPrompt.length()});
            JsonNode response = restClient.post()
                    .uri("/chat/completions")
                    .body(body)
                    .retrieve()
                    .body(JsonNode.class);
            JsonNode content = response == null
                    ? null
                    : response.path("choices").path(0).path("message").path("content");
            JsonNode firstChoice = response == null
                    ? null
                    : response.path("choices").path(0);
            if (firstChoice != null
                    && "length".equalsIgnoreCase(
                            firstChoice.path("finish_reason").asText())) {
                LOGGER.log(Level.WARNING,
                        "LLAMA_CPP_CHAT_TRUNCADO: modelo={0}, maxTokens={1}, tokensSalida={2}, respuestaChars={3}, razonamientoChars={4}",
                        new Object[]{model,
                                maxOutputTokens,
                                response.path("usage").path("completion_tokens").asText("?"),
                                content == null ? 0 : content.asText().length(),
                                firstChoice.path("message").path("reasoning_content").asText("").length()});
                throw new AiModelClient.ModelOutputTruncatedException(
                        "LlamaCppChat alcanzó el límite de tokens de salida.",
                        content == null ? "" : content.asText());
            }
            if (content == null || content.isNull() || content.asText().isBlank()) {
                throw new InvalidModelResponseException(
                        "LlamaCppChat devolvió una respuesta vacía.");
            }
            JsonNode timings = response.path("timings");
            LOGGER.log(Level.INFO,
                    "LLAMA_CPP_CHAT_RESPUESTA: modelo={0}, respuestaChars={1}, duracionMs={2}, tokensEntrada={3}, tokensSalida={4}, prefillMs={5}, generacionMs={6}",
                    new Object[]{model,
                            content.asText().length(),
                            (System.nanoTime() - startedAt) / 1_000_000,
                            response.path("usage").path("prompt_tokens").asText("?"),
                            response.path("usage").path("completion_tokens").asText("?"),
                            timings.path("prompt_ms").asText("?"),
                            timings.path("predicted_ms").asText("?")});
            return content.asText();
        } catch (RestClientException exception) {
            TaskCancellation.throwIfCancelled();
            LOGGER.log(Level.SEVERE,
                    "LLAMA_CPP_CHAT_ERROR: modelo={0}, detalle={1}",
                    new Object[]{model, exception.getMessage()});
            if (exception instanceof HttpStatusCodeException statusException
                    && statusException.getStatusCode().is4xxClientError()) {
                throw new ProviderRequestException(
                        statusException.getStatusCode().value(),
                        exception);
            }
            throw new ProviderUnavailableException(
                    "LlamaCppChat no está disponible.",
                    exception);
        }
    }
}
