package com.minerva.aiservice.service;

import java.text.Normalizer;
import java.util.Locale;

final class CurriculumTextPolicy {
    private CurriculumTextPolicy() {
    }

    static boolean isInstructionOrQuestion(String text) {
        if (text == null) {
            return true;
        }
        String trimmed = text.trim();
        if (trimmed.isBlank()) {
            return true;
        }
        if (trimmed.indexOf('?') >= 0
                || trimmed.matches("(?iu)^\\s*(sugiera|describa|explique|desarrolle|defina|analice|compare|evalúe|evalue|realice|propose|proponga|identifique|justifique)\\b.*")) {
            return true;
        }
        return false;
    }

    static String normalizeName(String value) {
        if (value == null) {
            return "";
        }
        return Normalizer.normalize(value, Normalizer.Form.NFD)
                .replaceAll("\\p{InCombiningDiacriticalMarks}+", "")
                .toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9]+", " ")
                .trim()
                .replaceAll("\\s+", " ");
    }
}
