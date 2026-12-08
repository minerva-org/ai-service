package com.minerva.aiservice.service;

import java.text.Normalizer;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

/** Normalización de texto compartida por las etapas del quiz. */
final class QuizText {
    private QuizText() {
    }

    /** Minúsculas, sin acentos y con espacios simples. */
    static String normalize(String value) {
        if (value == null) {
            return "";
        }
        String decomposed = Normalizer.normalize(value, Normalizer.Form.NFD)
                .replaceAll("\\p{M}+", "");
        return decomposed.toLowerCase(Locale.ROOT)
                .replaceAll("\\s+", " ")
                .trim();
    }

    /** Palabras significativas (4+ letras) sin acentos ni puntuación. */
    static Set<String> tokens(String value) {
        return Arrays.stream(normalize(value).split("[^\\p{L}\\p{N}]+"))
                .filter(token -> token.length() >= 4)
                .collect(Collectors.toCollection(LinkedHashSet::new));
    }

    static double jaccard(String left, String right) {
        Set<String> a = tokens(left);
        Set<String> b = tokens(right);
        if (a.isEmpty() || b.isEmpty()) {
            return normalize(left).equals(normalize(right)) ? 1 : 0;
        }
        long shared = a.stream().filter(b::contains).count();
        return (double) shared / (a.size() + b.size() - shared);
    }

    /**
     * Coincidencia de nombres del currículo: igual, o uno contiene al otro
     * cuando el más corto es lo bastante específico.
     */
    static boolean sameName(String candidate, String name) {
        String a = normalize(candidate);
        String b = normalize(name);
        if (a.isEmpty() || b.isEmpty()) {
            return false;
        }
        if (a.equals(b)) {
            return true;
        }
        String shorter = a.length() <= b.length() ? a : b;
        String longer = shorter == a ? b : a;
        return shorter.length() >= 4 && longer.contains(shorter);
    }
}
