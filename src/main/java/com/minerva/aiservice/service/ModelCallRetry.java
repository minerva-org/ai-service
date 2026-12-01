package com.minerva.aiservice.service;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/** Reintenta llamadas al modelo ante fallos temporales del proveedor. */
final class ModelCallRetry {
    private static final Logger LOGGER =
            Logger.getLogger(ModelCallRetry.class.getName());

    private final List<Duration> backoffs;

    private ModelCallRetry(List<Duration> backoffs) {
        this.backoffs = List.copyOf(backoffs);
    }

    static ModelCallRetry standard() {
        return new ModelCallRetry(List.of(Duration.ofSeconds(1), Duration.ofSeconds(3)));
    }

    static ModelCallRetry none() {
        return new ModelCallRetry(List.of());
    }

    static ModelCallRetry withBackoffs(List<Duration> backoffs) {
        return new ModelCallRetry(backoffs);
    }

    /** Solo se reintentan los fallos temporales; los rechazos no. */
    <T> T call(String label, Supplier<T> action) {
        int attempt = 0;
        while (true) {
            try {
                return action.get();
            } catch (AiModelClient.ProviderUnavailableException exception) {
                if (attempt >= backoffs.size()) {
                    throw exception;
                }
                Duration wait = backoffs.get(attempt++);
                LOGGER.log(Level.WARNING,
                        "MODELO_REINTENTO: operacion={0}, intento={1}, esperaMs={2}, tipoError={3}, detalle={4}",
                        new Object[]{label, attempt, wait.toMillis(),
                                exception.getClass().getSimpleName(),
                                exception.getMessage()});
                sleep(wait);
            }
        }
    }

    private static void sleep(Duration wait) {
        try {
            Thread.sleep(wait);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new CancellationException("Generación cancelada.");
        }
    }
}
