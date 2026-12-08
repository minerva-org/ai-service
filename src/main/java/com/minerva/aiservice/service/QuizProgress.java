package com.minerva.aiservice.service;

import java.util.List;

/** Avance de la generación de un quiz, etapa por etapa. */
public record QuizProgress(
        Etapa etapa,
        String mensaje,
        Integer actual,
        Integer total,
        List<String> advertencias) {

    public enum Etapa {
        INTERPRETANDO,
        PLANIFICANDO,
        GENERANDO,
        VALIDANDO,
        CORRIGIENDO
    }

    public QuizProgress {
        advertencias = advertencias == null ? List.of() : List.copyOf(advertencias);
    }

    static QuizProgress of(Etapa etapa, String mensaje, List<String> advertencias) {
        return new QuizProgress(etapa, mensaje, null, null, advertencias);
    }
}
