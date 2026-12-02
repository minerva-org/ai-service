package com.minerva.aiservice.service;

import java.util.List;
import java.util.logging.Level;
import java.util.logging.Logger;

import com.minerva.aiservice.dto.CurriculumGenerationRequest.CorrelacionRag;

import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Pide al modelo que elija, entre los candidatos de las fuentes, la definición
 * (o, si no existe, la información relevante) de un concepto. El texto devuelto
 * debe poder verificarse literalmente en el candidato citado.
 */
final class CurriculumConceptJudge {
    private static final Logger LOGGER =
            Logger.getLogger(CurriculumConceptJudge.class.getName());
    static final int MAX_QUOTE_CHARS = 600;
    static final int MAX_ATTEMPTS = 2;
    private static final int MAX_EXISTING_ITEMS = 3;
    private static final int MAX_EXISTING_CHARS = 300;
    private static final int LOGGED_RESPONSE_CHARS = 500;

    private static final String SYSTEM_PROMPT = """
            Eres un verificador de fuentes educativas. Recibes un concepto de un
            currículo y varios fragmentos candidatos extraídos de los documentos
            fuente. Tu tarea es elegir el fragmento que mejor explique ese concepto.
            Reglas:
            - Usa EXCLUSIVAMENTE el texto de los candidatos. No uses conocimiento
              previo, ni definiciones aprendidas en entrenamiento, ni contexto externo.
            - Prioriza una definición explícita del concepto (por ejemplo "X es...",
              "X se define como...", "X se denomina..."). Si no hay ninguna, elige
              información que describa directamente el concepto (tipo
              "informacion_relevante").
            - No confundas la definición de otro concepto relacionado con la del
              concepto pedido. Si el candidato define otra cosa, no es válido.
            - En "texto" copia LITERALMENTE una o dos oraciones completas del candidato
              elegido, sin parafrasear, resumir ni añadir palabras.
            - En "candidato" indica el número del candidato del que copiaste el texto.
            - Rechaza preguntas, ejercicios, instrucciones, bibliografía y texto
              administrativo.
            - Si ningún candidato sirve, responde tipo "ninguna", candidato 0 y texto "".
            - Si el concepto ya tiene contenido, se indica en "Contenido ya existente".
              Elige solo información relevante que sea DISTINTA y aporte algo que
              ese contenido no dice (otra definición, una característica, un
              ejemplo o un uso). No repitas ni parafrasees lo existente. Si los
              candidatos no aportan nada nuevo, responde tipo "ninguna".
            """;

    private final AiModelClient aiModelClient;
    private final ObjectMapper objectMapper;
    private final ModelCallRetry retry;

    CurriculumConceptJudge(
            AiModelClient aiModelClient,
            ObjectMapper objectMapper,
            ModelCallRetry retry) {
        this.aiModelClient = aiModelClient;
        this.objectMapper = objectMapper;
        this.retry = retry;
    }

    record ConceptJudgment(
            boolean relevante,
            List<String> contenido,
            String tipo,
            CorrelacionRag fuente) {
        static final ConceptJudgment NONE =
                new ConceptJudgment(false, List.of(), "ninguna", null);
    }

    /** Resultado de evaluar una respuesta: el juicio o el problema a corregir. */
    private record Verdict(ConceptJudgment judgment, String problem) {
    }

    ConceptJudgment judge(CurriculumConcept concept, List<CorrelacionRag> matches) {
        List<CorrelacionRag> candidates = matches.subList(
                0, Math.min(CurriculumCorrelationResolver.MAX_CANDIDATES, matches.size()));
        String userPrompt = buildUserPrompt(concept, candidates);
        logEvidence(concept, candidates, userPrompt);

        String correction = "";
        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
            long startedAt = System.nanoTime();
            final String prompt = correction.isEmpty()
                    ? userPrompt
                    : userPrompt + "\n\nCORRECCIÓN: " + correction;
            Verdict verdict;
            try {
                String raw = retry.call("juicio:" + concept.id(),
                        () -> aiModelClient.generateStructured(
                                SYSTEM_PROMPT,
                                prompt,
                                CurriculumGenerationSchema.schema()));
                logRaw(concept, attempt, raw);
                verdict = evaluate(raw, candidates, concept.existingContent());
            } catch (AiModelClient.InvalidModelResponseException
                    | AiModelClient.ModelOutputTruncatedException exception) {
                LOGGER.log(Level.WARNING,
                        "JUICIO_RESPUESTA_INVALIDA: conceptoId={0}, intento={1}, tipoError={2}, detalle={3}",
                        new Object[]{concept.id(), attempt,
                                exception.getClass().getSimpleName(),
                                exception.getMessage()});
                verdict = new Verdict(null,
                        "Tu respuesta anterior no fue un JSON válido y completo. Responde solo con el JSON pedido.");
            }
            if (verdict.problem() == null) {
                logResult(concept, verdict.judgment(), attempt, startedAt);
                return verdict.judgment();
            }
            LOGGER.log(Level.INFO,
                    "JUICIO_CORRECCION: conceptoId={0}, intento={1}, problema={2}",
                    new Object[]{concept.id(), attempt, verdict.problem()});
            correction = verdict.problem();
        }
        LOGGER.log(Level.WARNING,
                "JUICIO_DESCARTADO: conceptoId={0}, nombre={1}, intentos={2}, motivo={3}",
                new Object[]{concept.id(), concept.name(), MAX_ATTEMPTS, correction});
        return ConceptJudgment.NONE;
    }

    private Verdict evaluate(
            String raw,
            List<CorrelacionRag> candidates,
            List<String> existingContent) {
        JsonNode judgment;
        try {
            judgment = objectMapper.reader()
                    .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .readTree(normalize(raw));
        } catch (RuntimeException exception) {
            return problem("Tu respuesta no es un JSON válido. Responde solo con el JSON pedido.");
        }
        List<String> errors = CurriculumGenerationSchema.validate(judgment);
        if (!errors.isEmpty()) {
            return problem("Tu respuesta no cumple el formato: " + String.join(" ", errors));
        }
        String type = judgment.path("tipo").asString();
        if ("ninguna".equals(type)) {
            return new Verdict(ConceptJudgment.NONE, null);
        }
        int index = judgment.path("candidato").asInt();
        if (index < 1 || index > candidates.size()) {
            return problem("El candidato indicado no existe. Usa un número entre 1 y "
                    + candidates.size() + ".");
        }
        String quote = judgment.path("texto").asString().trim();
        if (quote.isEmpty() || quote.length() > MAX_QUOTE_CHARS) {
            return problem("El texto debe tener entre 1 y " + MAX_QUOTE_CHARS
                    + " caracteres: copia solo una o dos oraciones completas.");
        }
        if (CurriculumTextPolicy.isInstructionOrQuestion(quote)) {
            return problem("No uses preguntas ni instrucciones. Elige otro texto o responde tipo ninguna.");
        }
        if (repeatsExisting(quote, existingContent)) {
            return problem("Ese texto ya está en el contenido existente del concepto. "
                    + "Elige información distinta de otro candidato o responde tipo ninguna.");
        }
        CorrelacionRag chosen = candidates.get(index - 1);
        if (!CitationVerifier.isVerbatim(quote, chosen)) {
            return problem("El texto no aparece literalmente en el candidato " + index
                    + ". Copia exactamente una o dos oraciones de ese candidato o responde tipo ninguna.");
        }
        return new Verdict(new ConceptJudgment(true, List.of(quote), type, chosen), null);
    }

    private static Verdict problem(String message) {
        return new Verdict(null, message);
    }

    /** Igual o contenido en lo ya existente (o al revés), sin mayúsculas ni acentos. */
    private static boolean repeatsExisting(String quote, List<String> existingContent) {
        String normalizedQuote = CurriculumTextPolicy.normalizeName(quote);
        for (String existing : existingContent) {
            String normalizedExisting = CurriculumTextPolicy.normalizeName(existing);
            if (normalizedExisting.isEmpty()) {
                continue;
            }
            if (normalizedQuote.equals(normalizedExisting)
                    || normalizedExisting.contains(normalizedQuote)
                    || normalizedQuote.contains(normalizedExisting)) {
                return true;
            }
        }
        return false;
    }

    private static String buildUserPrompt(
            CurriculumConcept concept,
            List<CorrelacionRag> candidates) {
        StringBuilder prompt = new StringBuilder()
                .append("Concepto: ").append(concept.name()).append('\n')
                .append("Ruta: ").append(concept.ruta()).append("\n\n");
        appendExistingContent(prompt, concept.existingContent());
        prompt.append("Candidatos:\n\n");
        for (int index = 0; index < candidates.size(); index++) {
            CorrelacionRag candidate = candidates.get(index);
            prompt.append("Candidato ").append(index + 1)
                    .append(" (").append(originLabel(candidate))
                    .append("; fuente: ").append(candidate.documentoNombre())
                    .append(", fragmento ").append(candidate.indiceFragmento())
                    .append(")\n[contexto anterior] ").append(nullToEmpty(candidate.textoAnterior()))
                    .append("\n[fragmento] ").append(candidate.texto())
                    .append("\n[contexto posterior] ").append(nullToEmpty(candidate.textoPosterior()))
                    .append("\n\n");
        }
        return prompt.toString();
    }

    private static void appendExistingContent(StringBuilder prompt, List<String> existing) {
        if (existing.isEmpty()) {
            return;
        }
        prompt.append("Contenido ya existente (no lo repitas):\n");
        for (int index = 0; index < Math.min(MAX_EXISTING_ITEMS, existing.size()); index++) {
            String item = existing.get(index);
            prompt.append("- ")
                    .append(item.length() > MAX_EXISTING_CHARS
                            ? item.substring(0, MAX_EXISTING_CHARS) + "..."
                            : item)
                    .append('\n');
        }
        prompt.append('\n');
    }

    private static String originLabel(CorrelacionRag candidate) {
        String origin = candidate.origen() == null ? "" : candidate.origen();
        return switch (origin) {
            case "LEXICA_DEFINICION" -> "el nombre aparece con forma de definición";
            case "LEXICA" -> "el nombre aparece en el texto";
            case "VECTORIAL" -> "similitud semántica, sin mención exacta";
            default -> "origen no indicado";
        };
    }

    private void logEvidence(
            CurriculumConcept concept,
            List<CorrelacionRag> candidates,
            String userPrompt) {
        StringBuilder summary = new StringBuilder();
        for (int index = 0; index < candidates.size(); index++) {
            CorrelacionRag candidate = candidates.get(index);
            summary.append(index + 1).append('=')
                    .append(candidate.origen()).append(':')
                    .append(candidate.documentoId()).append('#')
                    .append(candidate.indiceFragmento()).append(' ');
        }
        LOGGER.log(Level.INFO,
                "JUICIO_EVIDENCIA: proveedor={0}, modelo={1}, conceptoId={2}, nombre={3}, ruta={4}, candidatos={5}, detalle={6}, promptChars={7}",
                new Object[]{aiModelClient.provider(), aiModelClient.model(),
                        concept.id(), concept.name(), concept.ruta(),
                        candidates.size(), summary.toString().trim(), userPrompt.length()});
    }

    private void logRaw(CurriculumConcept concept, int attempt, String raw) {
        String text = raw == null ? "" : raw;
        LOGGER.log(Level.INFO,
                "JUICIO_JSON: proveedor={0}, modelo={1}, conceptoId={2}, intento={3}, respuesta={4}",
                new Object[]{aiModelClient.provider(), aiModelClient.model(),
                        concept.id(), attempt,
                        text.length() > LOGGED_RESPONSE_CHARS
                                ? text.substring(0, LOGGED_RESPONSE_CHARS) + "..."
                                : text});
    }

    private void logResult(
            CurriculumConcept concept,
            ConceptJudgment judgment,
            int attempt,
            long startedAt) {
        CorrelacionRag source = judgment.fuente();
        LOGGER.log(Level.INFO,
                "JUICIO_RESULTADO: conceptoId={0}, relevante={1}, tipo={2}, documento={3}, fragmento={4}, origen={5}, intento={6}, duracionMs={7}",
                new Object[]{concept.id(), judgment.relevante(), judgment.tipo(),
                        source == null ? "-" : source.documentoNombre(),
                        source == null ? "-" : source.indiceFragmento(),
                        source == null ? "-" : source.origen(),
                        attempt, (System.nanoTime() - startedAt) / 1_000_000});
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    private static String normalize(String raw) {
        if (raw == null) {
            return "";
        }
        return raw
                .replace("```json", "")
                .replace("```", "")
                .trim();
    }
}
