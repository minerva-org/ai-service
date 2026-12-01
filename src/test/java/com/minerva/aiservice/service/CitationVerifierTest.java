package com.minerva.aiservice.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import com.minerva.aiservice.dto.CurriculumGenerationRequest.CorrelacionRag;

class CitationVerifierTest {

    @Test
    void acceptsQuoteIgnoringCaseAccentsAndPunctuation() {
        CorrelacionRag candidate = candidate("", "Scrum es un marco de trabajo, liviano y útil.", "");

        assertTrue(CitationVerifier.isVerbatim("SCRUM ES UN MARCO DE TRABAJO LIVIANO", candidate));
    }

    @Test
    void acceptsQuoteTakenFromNeighborContext() {
        CorrelacionRag candidate = candidate(
                "El marco se basa en el empirismo y el pensamiento Lean.",
                "Texto central distinto.", "");

        assertTrue(CitationVerifier.isVerbatim(
                "El marco se basa en el empirismo y el pensamiento Lean", candidate));
    }

    @Test
    void acceptsQuoteSpanningOverlappingChunks() {
        String overlap = "esta frase se repite al final y al inicio de ambos fragmentos";
        CorrelacionRag candidate = candidate("",
                "Inicio de la definicion que continua " + overlap,
                overlap + " y termina aqui con el cierre.");

        assertTrue(CitationVerifier.isVerbatim(
                "definicion que continua " + overlap + " y termina aqui", candidate));
    }

    @Test
    void rejectsTextNotPresentInTheCandidate() {
        CorrelacionRag candidate = candidate("", "Scrum es un marco de trabajo liviano.", "");

        assertFalse(CitationVerifier.isVerbatim(
                "Scrum es la metodología más usada del mundo", candidate));
    }

    @Test
    void rejectsTooShortOrBlankQuotes() {
        CorrelacionRag candidate = candidate("", "Scrum es un marco de trabajo liviano.", "");

        assertFalse(CitationVerifier.isVerbatim("Scrum", candidate));
        assertFalse(CitationVerifier.isVerbatim("   ", candidate));
        assertFalse(CitationVerifier.isVerbatim(null, candidate));
        assertFalse(CitationVerifier.isVerbatim("Scrum es un marco", null));
    }

    @Test
    void stitchKeepsBothPartsWhenThereIsNoOverlap() {
        assertEquals("uno dos", CitationVerifier.stitch("uno", "dos"));
        assertEquals("uno", CitationVerifier.stitch("uno", ""));
        assertEquals("dos", CitationVerifier.stitch("", "dos"));
    }

    private static CorrelacionRag candidate(String previous, String text, String next) {
        return new CorrelacionRag("C1", "D1", "guia.pdf", 1,
                text, previous, next, 0.0, "LEXICA");
    }
}
