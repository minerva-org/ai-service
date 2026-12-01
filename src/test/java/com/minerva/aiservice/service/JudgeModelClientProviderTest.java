package com.minerva.aiservice.service;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;

import org.junit.jupiter.api.Test;

class JudgeModelClientProviderTest {

    @Test
    void picksTheClientMatchingTheConfiguredProvider() {
        AiModelClient local = client("llama-cpp");
        AiModelClient claude = client("claude");

        assertSame(claude,
                new JudgeModelClientProvider(List.of(local, claude), "claude").get());
        assertSame(local,
                new JudgeModelClientProvider(List.of(local, claude), "llama-cpp").get());
    }

    @Test
    void failsClearlyWhenTheProviderIsNotLoaded() {
        IllegalStateException failure = assertThrows(IllegalStateException.class,
                () -> new JudgeModelClientProvider(List.of(client("llama-cpp")), "claude"));

        assertTrue(failure.getMessage().contains("AI_JUDGE_PROVIDER=claude"));
        assertTrue(failure.getMessage().contains("llama-cpp"));
    }

    @Test
    void failsWhenNoClientIsLoaded() {
        assertThrows(IllegalStateException.class,
                () -> new JudgeModelClientProvider(List.of(), "claude"));
    }

    private static AiModelClient client(String provider) {
        AiModelClient client = mock(AiModelClient.class);
        when(client.provider()).thenReturn(provider);
        return client;
    }
}
