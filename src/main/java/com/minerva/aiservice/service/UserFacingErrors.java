package com.minerva.aiservice.service;

import java.util.concurrent.CancellationException;

/** Traduce excepciones internas a mensajes comprensibles para el usuario final. */
final class UserFacingErrors {
    static final String UNAVAILABLE =
            "El servicio de inteligencia artificial no está disponible en este momento. Intenta de nuevo en unos minutos.";
    static final String TIMEOUT =
            "La inteligencia artificial tardó demasiado en responder. Intenta de nuevo.";
    static final String REJECTED =
            "No pudimos completar la solicitud con la inteligencia artificial. Intenta de nuevo y, si el problema continúa, avisa al administrador.";
    static final String UNUSABLE_RESPONSE =
            "La inteligencia artificial devolvió una respuesta que no pudimos usar. Intenta de nuevo.";
    static final String INVALID_REQUEST =
            "La solicitud no es válida. Revisa el currículo e intenta de nuevo.";
    static final String CANCELLED = "La generación fue cancelada.";
    static final String UNEXPECTED =
            "Ocurrió un problema inesperado. Intenta de nuevo y, si continúa, avisa al administrador.";

    private UserFacingErrors() {
    }

    static String message(Throwable exception) {
        if (exception instanceof CancellationException) {
            return CANCELLED;
        }
        if (exception instanceof QuizGenerationService.InsufficientQuizContentException
                || exception instanceof PromptScopeGuard.PromptOutOfScopeException) {
            return exception.getMessage();
        }
        if (exception instanceof AiModelClient.ProviderTimeoutException) {
            return TIMEOUT;
        }
        if (exception instanceof AiModelClient.ProviderUnavailableException) {
            return UNAVAILABLE;
        }
        if (exception instanceof AiModelClient.ProviderRequestException) {
            return REJECTED;
        }
        if (exception instanceof AiModelClient.InvalidModelResponseException
                || exception instanceof AiModelClient.ModelOutputTruncatedException) {
            return UNUSABLE_RESPONSE;
        }
        if (exception instanceof TaskStoreService.InvalidTaskRequestException
                || exception instanceof CurriculumGenerationService.InvalidCurriculumTreeException) {
            return INVALID_REQUEST;
        }
        return UNEXPECTED;
    }
}
