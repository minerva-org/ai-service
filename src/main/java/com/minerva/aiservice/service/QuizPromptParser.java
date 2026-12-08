package com.minerva.aiservice.service;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Lectura determinista del prompt del docente: cantidades y números de unidad.
 * Es la fuente principal para cifras; el modelo solo completa lo que esto no
 * encuentra.
 */
final class QuizPromptParser {

    enum Elemento { NINGUNO, UNIDAD, TEMA, CONCEPTO }

    record PerElement(int cantidad, Elemento elemento) {
    }

    private static final Map<String, Integer> WORDS = Map.ofEntries(
            Map.entry("uno", 1), Map.entry("una", 1), Map.entry("un", 1),
            Map.entry("dos", 2), Map.entry("tres", 3), Map.entry("cuatro", 4),
            Map.entry("cinco", 5), Map.entry("seis", 6), Map.entry("siete", 7),
            Map.entry("ocho", 8), Map.entry("nueve", 9), Map.entry("diez", 10),
            Map.entry("once", 11), Map.entry("doce", 12), Map.entry("trece", 13),
            Map.entry("catorce", 14), Map.entry("quince", 15),
            Map.entry("dieciseis", 16), Map.entry("diecisiete", 17),
            Map.entry("dieciocho", 18), Map.entry("diecinueve", 19),
            Map.entry("veinte", 20), Map.entry("veinticinco", 25),
            Map.entry("treinta", 30), Map.entry("cuarenta", 40),
            Map.entry("cincuenta", 50), Map.entry("cien", 100));

    private static final Map<String, Integer> ROMAN = Map.ofEntries(
            Map.entry("i", 1), Map.entry("ii", 2), Map.entry("iii", 3),
            Map.entry("iv", 4), Map.entry("v", 5), Map.entry("vi", 6),
            Map.entry("vii", 7), Map.entry("viii", 8), Map.entry("ix", 9),
            Map.entry("x", 10));

    private static final String NUM =
            "(\\d{1,3}|" + String.join("|", WORDS.keySet().stream()
                    .sorted((a, b) -> b.length() - a.length()).toList()) + ")";
    private static final String UNIT_NUM =
            "(?:\\d{1,2}|" + String.join("|", WORDS.keySet().stream()
                    .filter(word -> !word.equals("un") && !word.equals("una"))
                    .sorted((a, b) -> b.length() - a.length()).toList())
                    + "|x|ix|viii|vii|vi|v|iv|iii|ii|i)";
    private static final String QUESTION =
            "(?:preguntas?|reactivos?|items?|ejercicios?)";

    private static final Pattern PER_ELEMENT = Pattern.compile(
            "\\b" + NUM + "\\s+" + QUESTION
                    + "\\s+(?:(?:de|por|para|sobre|en)\\s+(?:cada|todos los|todas las)|por)\\s+"
                    + "(unidad(?:es)?|temas?|subtemas?|conceptos?)\\b");
    private static final Pattern EXPLICIT = Pattern.compile(
            "\\b" + NUM + "\\s+" + QUESTION + "\\b");
    private static final Pattern QUIZ_OF = Pattern.compile(
            "\\b(?:quiz|cuestionario|examen|evaluacion)\\s+(?:de|con)\\s+"
                    + NUM + "\\b(?!\\s*(?:unidad|tema|subtema|concepto))");
    private static final Pattern UNITS = Pattern.compile(
            "\\bunidad(?:es)?\\s+(" + UNIT_NUM + "(?:\\s*(?:,|y|e|-|a|al)\\s*"
                    + UNIT_NUM + ")*)\\b");
    private static final Pattern ANY_NUMBER = Pattern.compile("\\b" + NUM + "\\b");

    private QuizPromptParser() {
    }

    static Optional<PerElement> perElement(String prompt) {
        Matcher matcher = PER_ELEMENT.matcher(QuizText.normalize(prompt));
        if (!matcher.find()) {
            return Optional.empty();
        }
        Integer cantidad = number(matcher.group(1));
        String element = matcher.group(2);
        Elemento elemento = element.startsWith("unidad") ? Elemento.UNIDAD
                : element.startsWith("tema") ? Elemento.TEMA
                : Elemento.CONCEPTO;
        return cantidad == null || cantidad <= 0
                ? Optional.empty()
                : Optional.of(new PerElement(cantidad, elemento));
    }

    static Optional<Integer> explicitCount(String prompt) {
        String normalized = QuizText.normalize(prompt);
        for (Pattern pattern : List.of(EXPLICIT, QUIZ_OF)) {
            Matcher matcher = pattern.matcher(normalized);
            if (matcher.find()) {
                Integer value = number(matcher.group(1));
                if (value != null && value > 0) {
                    return Optional.of(value);
                }
            }
        }
        return Optional.empty();
    }

    /** Números de unidad mencionados: "unidad 2", "unidades 1, 2 y 3", "unidades 1 a 3". */
    static List<Integer> unitNumbers(String prompt) {
        Set<Integer> numbers = new LinkedHashSet<>();
        Matcher matcher = UNITS.matcher(QuizText.normalize(prompt));
        while (matcher.find()) {
            String list = matcher.group(1);
            Matcher range = Pattern.compile(
                    "(" + UNIT_NUM + ")\\s*(?:-|a|al)\\s*(" + UNIT_NUM + ")")
                    .matcher(list);
            if (range.matches()) {
                Integer from = unitNumber(range.group(1));
                Integer to = unitNumber(range.group(2));
                if (from != null && to != null && from <= to && to - from < 20) {
                    for (int value = from; value <= to; value++) {
                        numbers.add(value);
                    }
                    continue;
                }
            }
            for (String part : list.split("\\s*(?:,|\\by\\b|\\be\\b)\\s*")) {
                Integer value = unitNumber(part.trim());
                if (value != null) {
                    numbers.add(value);
                }
            }
        }
        return new ArrayList<>(numbers);
    }

    /** Cifras que aparecen en el prompt, para no aceptar números inventados por el modelo. */
    static Set<Integer> numbersMentioned(String prompt) {
        Set<Integer> numbers = new LinkedHashSet<>();
        Matcher matcher = ANY_NUMBER.matcher(QuizText.normalize(prompt));
        while (matcher.find()) {
            Integer value = number(matcher.group(1));
            if (value != null) {
                numbers.add(value);
            }
        }
        return numbers;
    }

    private static Integer number(String token) {
        if (token == null) {
            return null;
        }
        if (token.chars().allMatch(Character::isDigit)) {
            return Integer.parseInt(token);
        }
        return WORDS.get(token);
    }

    private static Integer unitNumber(String token) {
        Integer value = number(token);
        return value != null ? value : ROMAN.get(token);
    }
}
