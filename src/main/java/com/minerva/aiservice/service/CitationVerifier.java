package com.minerva.aiservice.service;

import com.minerva.aiservice.dto.CurriculumGenerationRequest.CorrelacionRag;

/**
 * Comprueba que un texto devuelto por el modelo aparece, tal cual, en el
 * candidato de la fuente (ignorando mayúsculas, acentos, puntuación y saltos).
 */
final class CitationVerifier {
    static final int MIN_QUOTE_CHARS = 12;
    static final int MIN_OVERLAP_CHARS = 20;

    private CitationVerifier() {
    }

    static boolean isVerbatim(String quote, CorrelacionRag candidate) {
        String normalizedQuote = CurriculumTextPolicy.normalizeName(quote);
        if (normalizedQuote.length() < MIN_QUOTE_CHARS || candidate == null) {
            return false;
        }
        String previous = CurriculumTextPolicy.normalizeName(candidate.textoAnterior());
        String current = CurriculumTextPolicy.normalizeName(candidate.texto());
        String next = CurriculumTextPolicy.normalizeName(candidate.textoPosterior());
        String stitched = stitch(stitch(previous, current), next);
        return stitched.contains(normalizedQuote);
    }

    /** Une dos fragmentos consecutivos quitando el solapamiento duplicado. */
    static String stitch(String first, String second) {
        if (first.isEmpty()) {
            return second;
        }
        if (second.isEmpty()) {
            return first;
        }
        int max = Math.min(first.length(), second.length());
        for (int length = max; length >= MIN_OVERLAP_CHARS; length--) {
            if (first.endsWith(second.substring(0, length))) {
                return first + second.substring(length);
            }
        }
        return first + " " + second;
    }
}
