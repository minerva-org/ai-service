package com.minerva.aiservice.service;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import com.sun.net.httpserver.HttpServer;

import tools.jackson.databind.ObjectMapper;

class LlamaCppChatClientTest {
    private HttpServer server;
    private final CountDownLatch releaseServer = new CountDownLatch(1);

    @AfterEach
    void stopServer() {
        releaseServer.countDown();
        if (server != null) {
            server.stop(0);
        }
    }

    // Cancelar una tarea interrumpe su hilo: no debe confundirse con llama.cpp caído
    // (eso dispararía reintentos y un log de error).
    @Test
    void reportsInterruptedCallAsCancellation() throws Exception {
        CountDownLatch received = new CountDownLatch(1);
        server = HttpServer.create(new InetSocketAddress(0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            received.countDown();
            try {
                releaseServer.await(20, TimeUnit.SECONDS);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            exchange.close();
        });
        server.start();
        LlamaCppChatClient client = new LlamaCppChatClient(
                new ObjectMapper(),
                "http://127.0.0.1:" + server.getAddress().getPort() + "/v1",
                "gemma-chat",
                Duration.ofSeconds(60),
                100);

        AtomicReference<Throwable> thrown = new AtomicReference<>();
        Thread worker = new Thread(() -> {
            try {
                client.generateStructured("sistema", "usuario", Map.of("type", "object"));
            } catch (Throwable throwable) {
                thrown.set(throwable);
            }
        });
        worker.start();
        assertTrue(received.await(5, TimeUnit.SECONDS));

        worker.interrupt();
        worker.join(5_000);

        assertFalse(worker.isAlive());
        assertInstanceOf(CancellationException.class, thrown.get());
    }
}
