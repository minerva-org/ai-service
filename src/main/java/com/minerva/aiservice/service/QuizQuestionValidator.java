package com.minerva.aiservice.service;

import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import com.minerva.aiservice.dto.QuizGenerationRequest.ConceptInput;
import com.minerva.aiservice.dto.QuizGenerationRequest.ContentInput;
import com.minerva.aiservice.dto.QuizGenerationResponse.OptionDTO;
import com.minerva.aiservice.dto.QuizGenerationResponse.QuestionDTO;

import jakarta.validation.Validator;

/**
 * Reglas que toda pregunta debe cumplir, con el motivo de rechazo en lenguaje
 * claro para poder pedirle al modelo que lo corrija.
 */
final class QuizQuestionValidator {
    private static final double DUPLICATE_SIMILARITY = 0.8;
    private static final double EVIDENCE_COVERAGE = 0.85;

    private final Validator validator;

    QuizQuestionValidator(Validator validator) {
        this.validator = validator;
    }

    /** Vacío si la pregunta es válida; si no, el motivo. */
    Optional<String> problem(
            QuestionDTO question,
            ConceptInput concept,
            List<QuestionDTO> accepted) {
        if (question == null || !validator.validate(question).isEmpty()
                || question.question() == null || question.question().isBlank()) {
            return Optional.of("faltan campos obligatorios");
        }
        if (!concept.id().equals(question.conceptId())) {
            return Optional.of("el conceptId no corresponde al subtema solicitado");
        }
        if (!concept.name().equalsIgnoreCase(question.conceptName())) {
            return Optional.of("el conceptName no corresponde al subtema solicitado");
        }
        List<OptionDTO> options = question.options();
        if (options.size() < 2 || options.size() > 6) {
            return Optional.of("debe tener entre 2 y 6 opciones");
        }
        long correct = options.stream().filter(OptionDTO::isCorrect).count();
        if (correct != 1) {
            return Optional.of(correct == 0
                    ? "no tiene una opción correcta"
                    : "tiene " + correct + " opciones correctas");
        }
        Set<String> texts = new HashSet<>();
        for (OptionDTO option : options) {
            if (option.text() == null || option.text().isBlank()
                    || !texts.add(QuizText.normalize(option.text()))) {
                return Optional.of("tiene opciones vacías o repetidas");
            }
        }
        if (!evidenceSupported(question.evidence(), concept)) {
            return Optional.of("la evidencia no aparece en el contenido del subtema");
        }
        for (QuestionDTO other : accepted) {
            if (other != question && isDuplicate(other.question(), question.question())) {
                return Optional.of("repite una pregunta ya generada");
            }
        }
        return Optional.empty();
    }

    static boolean isDuplicate(String left, String right) {
        return QuizText.normalize(left).equals(QuizText.normalize(right))
                || QuizText.jaccard(left, right) >= DUPLICATE_SIMILARITY;
    }

    /**
     * La evidencia debe venir del contenido del subtema: literal, o con casi
     * todas sus palabras presentes (tolera cambios de puntuación o artículos).
     */
    static boolean evidenceSupported(String evidence, ConceptInput concept) {
        String normalizedEvidence = QuizText.normalize(evidence);
        if (normalizedEvidence.isEmpty()) {
            return false;
        }
        List<String> contents = concept.content().stream()
                .map(ContentInput::description)
                .map(QuizText::normalize)
                .filter(text -> !text.isEmpty())
                .toList();
        if (contents.stream().anyMatch(content -> content.contains(normalizedEvidence)
                || normalizedEvidence.contains(content))) {
            return true;
        }
        Set<String> evidenceTokens = QuizText.tokens(evidence);
        if (evidenceTokens.size() < 4) {
            return false;
        }
        Set<String> contentTokens = new HashSet<>();
        contents.forEach(content -> contentTokens.addAll(QuizText.tokens(content)));
        long present = evidenceTokens.stream().filter(contentTokens::contains).count();
        return (double) present / evidenceTokens.size() >= EVIDENCE_COVERAGE;
    }
}
