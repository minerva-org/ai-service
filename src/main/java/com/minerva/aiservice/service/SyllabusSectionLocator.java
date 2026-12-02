package com.minerva.aiservice.service;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Aísla la sección del temario (temas y subtemas) de un plan de estudios para
 * que el modelo no extraiga caracterización, actividades, evaluación, etc.
 */
final class SyllabusSectionLocator {
    private static final int MIN_SECTION_CHARS = 120;
    private static final int MIN_NOISE_LENGTH = 12;
    private static final int NOISE_REPEATS = 3;

    // La línea completa debe ser el encabezado, para no confundirlo con prosa.
    private static final Pattern HEADING = Pattern.compile(
            "^(?:(\\d{1,2})[.)]?\\s*)?(?:temario|contenidos? tematicos?|contenido programatico"
                    + "|programa analitico|temas y subtemas|unidades? tematicas?"
                    + "|unidades? de aprendizaje|contenido de la asignatura"
                    + "|contenido del curso|plan tematico)\\s*[:.]?$");

    // Secciones que suelen seguir al temario; también deben ser la línea completa.
    private static final Pattern NEXT_SECTION = Pattern.compile(
            "^(?:\\d{1,2}[.)]\\s*)?(?:actividades de aprendizaje(?: de los temas)?"
                    + "|actividades de ensenanza|proyecto de asignatura"
                    + "|evaluacion por competencias|criterios de evaluacion"
                    + "|evaluacion y acreditacion"
                    + "|competencias? (?:previas|a desarrollar|especificas?)"
                    + "|intencion didactica|caracterizacion de la asignatura"
                    + "|participantes en el diseno[\\w\\s]*)\\s*[:.]?$");

    // También pueden ser hojas del propio temario ("Fuentes de Información" bajo
    // "Complementarios"), así que solo cortan cuando llevan número de sección.
    private static final Pattern NEXT_NUMBERED_SECTION = Pattern.compile(
            "^\\d{1,2}[.)]\\s*(?:practicas?(?:\\(s\\))?|fuentes de informacion"
                    + "|bibliografia|referencias bibliograficas)\\s*[:.]?$");

    private static final Pattern PAGE_MARKER = Pattern.compile("^## pagina \\d+$");

    private SyllabusSectionLocator() {
    }

    /** Devuelve el texto del temario, o vacío si el documento no tiene uno reconocible. */
    static Optional<String> locate(String text) {
        if (text == null || text.isBlank()) {
            return Optional.empty();
        }
        List<String> lines = text.lines().toList();
        List<String> normalized = new ArrayList<>(lines.size());
        Map<String, Integer> frequency = new HashMap<>();
        for (String line : lines) {
            String value = normalize(line);
            normalized.add(value);
            frequency.merge(noiseKey(value), 1, Integer::sum);
        }

        String best = null;
        for (int index = 0; index < lines.size(); index++) {
            Matcher heading = HEADING.matcher(normalized.get(index));
            if (!heading.matches()) {
                continue;
            }
            Integer number = heading.group(1) == null
                    ? null
                    : Integer.valueOf(heading.group(1));
            int end = findEnd(normalized, index + 1, number);
            String section = join(lines, normalized, frequency, index, end);
            if (section.length() >= MIN_SECTION_CHARS
                    && (best == null || section.length() > best.length())) {
                best = section;
            }
        }
        return Optional.ofNullable(best);
    }

    private static int findEnd(List<String> normalized, int from, Integer sectionNumber) {
        Pattern numberedNext = sectionNumber == null
                ? null
                : Pattern.compile("^" + (sectionNumber + 1) + "[.)]\\s+\\S.*");
        for (int index = from; index < normalized.size(); index++) {
            String line = normalized.get(index);
            if (NEXT_SECTION.matcher(line).matches()
                    || NEXT_NUMBERED_SECTION.matcher(line).matches()
                    || (numberedNext != null && numberedNext.matcher(line).matches())) {
                return index;
            }
        }
        return normalized.size();
    }

    // Encabezados y pies de página se repiten en cada hoja y contaminan el temario.
    private static String join(
            List<String> lines,
            List<String> normalized,
            Map<String, Integer> frequency,
            int start,
            int end) {
        List<String> kept = new ArrayList<>();
        for (int index = start; index < end; index++) {
            String value = normalized.get(index);
            boolean repeated = value.length() >= MIN_NOISE_LENGTH
                    && frequency.get(noiseKey(value)) >= NOISE_REPEATS;
            if (!value.isEmpty() && !PAGE_MARKER.matcher(value).matches() && !repeated) {
                kept.add(lines.get(index).strip());
            }
        }
        return String.join("\n", kept);
    }

    private static String noiseKey(String normalizedLine) {
        return normalizedLine.replaceAll("\\d", "#");
    }

    private static String normalize(String line) {
        return Normalizer.normalize(line.strip(), Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "")
                .toLowerCase(Locale.ROOT)
                .replaceAll("\\s+", " ");
    }
}
