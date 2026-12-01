package com.minerva.aiservice.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.util.concurrent.CancellationException;

import org.junit.jupiter.api.Test;

class UserFacingErrorsTest {

    @Test
    void mapsEveryKnownFailureToItsFriendlyMessage() {
        RuntimeException cause = new RuntimeException("detalle tecnico");

        assertEquals(UserFacingErrors.TIMEOUT, UserFacingErrors.message(
                new AiModelClient.ProviderTimeoutException("x", cause)));
        assertEquals(UserFacingErrors.UNAVAILABLE, UserFacingErrors.message(
                new AiModelClient.ProviderUnavailableException("x", cause)));
        assertEquals(UserFacingErrors.REJECTED, UserFacingErrors.message(
                new AiModelClient.ProviderRequestException(429, cause)));
        assertEquals(UserFacingErrors.UNUSABLE_RESPONSE, UserFacingErrors.message(
                new AiModelClient.InvalidModelResponseException("json roto")));
        assertEquals(UserFacingErrors.UNUSABLE_RESPONSE, UserFacingErrors.message(
                new AiModelClient.ModelOutputTruncatedException("corto", "")));
        assertEquals(UserFacingErrors.INVALID_REQUEST, UserFacingErrors.message(
                new CurriculumGenerationService.InvalidCurriculumTreeException("arbol")));
        assertEquals(UserFacingErrors.INVALID_REQUEST, UserFacingErrors.message(
                new TaskStoreService.InvalidTaskRequestException("datos")));
        assertEquals(UserFacingErrors.CANCELLED, UserFacingErrors.message(
                new CancellationException("x")));
    }

    @Test
    void unknownFailuresNeverLeakTechnicalDetails() {
        String message = UserFacingErrors.message(
                new NullPointerException("Cannot invoke \"String.length()\""));

        assertEquals(UserFacingErrors.UNEXPECTED, message);
        assertFalse(message.contains("invoke"));
        assertEquals(UserFacingErrors.UNEXPECTED, UserFacingErrors.message(null));
    }

    @Test
    void messagesContainNoTechnicalVocabulary() {
        for (String message : new String[]{
                UserFacingErrors.UNAVAILABLE, UserFacingErrors.TIMEOUT,
                UserFacingErrors.REJECTED, UserFacingErrors.UNUSABLE_RESPONSE,
                UserFacingErrors.INVALID_REQUEST, UserFacingErrors.CANCELLED,
                UserFacingErrors.UNEXPECTED}) {
            assertFalse(message.matches("(?is).*(exception|http|json|api key|token|timeout|stack).*"),
                    message);
        }
    }
}
