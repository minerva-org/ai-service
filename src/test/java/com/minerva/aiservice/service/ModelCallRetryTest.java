package com.minerva.aiservice.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

class ModelCallRetryTest {
    private static final ModelCallRetry RETRY =
            ModelCallRetry.withBackoffs(List.of(Duration.ZERO, Duration.ZERO));

    @Test
    void retriesTemporaryFailuresUntilSuccess() {
        AtomicInteger calls = new AtomicInteger();

        String result = RETRY.call("prueba", () -> {
            if (calls.incrementAndGet() < 3) {
                throw new AiModelClient.ProviderUnavailableException(
                        "caido", new RuntimeException());
            }
            return "ok";
        });

        assertEquals("ok", result);
        assertEquals(3, calls.get());
    }

    @Test
    void givesUpAfterTheConfiguredAttempts() {
        AtomicInteger calls = new AtomicInteger();

        assertThrows(AiModelClient.ProviderTimeoutException.class,
                () -> RETRY.call("prueba", () -> {
                    calls.incrementAndGet();
                    throw new AiModelClient.ProviderTimeoutException(
                            "lento", new RuntimeException());
                }));

        assertEquals(3, calls.get());
    }

    @Test
    void doesNotRetryRejectedRequests() {
        AtomicInteger calls = new AtomicInteger();

        assertThrows(AiModelClient.ProviderRequestException.class,
                () -> RETRY.call("prueba", () -> {
                    calls.incrementAndGet();
                    throw new AiModelClient.ProviderRequestException(
                            401, new RuntimeException());
                }));

        assertEquals(1, calls.get());
    }

    @Test
    void noneNeverRetries() {
        AtomicInteger calls = new AtomicInteger();

        assertThrows(AiModelClient.ProviderUnavailableException.class,
                () -> ModelCallRetry.none().call("prueba", () -> {
                    calls.incrementAndGet();
                    throw new AiModelClient.ProviderUnavailableException(
                            "caido", new RuntimeException());
                }));

        assertEquals(1, calls.get());
    }

    @Test
    void interruptionWhileWaitingCancelsTheCall() {
        ModelCallRetry waiting = ModelCallRetry.withBackoffs(List.of(Duration.ofSeconds(30)));
        Thread.currentThread().interrupt();

        try {
            assertThrows(CancellationException.class,
                    () -> waiting.call("prueba", () -> {
                        throw new AiModelClient.ProviderUnavailableException(
                                "caido", new RuntimeException());
                    }));
        } finally {
            Thread.interrupted();
        }
    }
}
