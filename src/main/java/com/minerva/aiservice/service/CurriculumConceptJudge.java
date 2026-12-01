package com.minerva.aiservice.service;

import java.util.ArrayList;
import java.util.List;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import com.minerva.aiservice.dto.CurriculumGenerationRequest.CorrelacionRag;

final class CurriculumConceptJudge {
    private final AiModelClient aiModelClient;
    private final ObjectMapper objectMapper;

    CurriculumConceptJudge(
            AiModelClient aiModelClient,
            ObjectMapper objectMapper) {
        this.aiModelClient = aiModelClient;
        this.objectMapper = objectMapper;
    }

    ConceptJudgment judge(
            CurriculumConcept concept,
            List<CorrelacionRag> matches) {
        CorrelacionRag match = matches.getFirst();
        String evidence =
                "Fuente: " + match.documentoNombre()
                        + ", fragmento " + match.indiceFragmento()
                        + ", distancia " + match.distancia()
                        + "\n" + match.texto();
        String system = """
                Decide si el fragmento contiene contenido curricular relevante
                para un concepto existente. No generes conocimientos externos.
                Extrae como maximo 1 descripcion breve, declarativa y verificable.
                Rechaza preguntas, ejercicios, instrucciones imperativas, bibliografia
                y texto administrativo. Si no hay evidencia clara, relevante=false
                y contenido=[].
                """;
        String user = """
                Concepto:
                - id: """ + concept.id() + """
                - ruta: """ + concept.ruta() + """
                - nombre: """ + concept.name() + """

                Fragmento RAG mas cercano:
                """ + evidence;
        try {
            String raw = aiModelClient.generateStructured(
                    system,
                    user,
                    CurriculumGenerationSchema.schema());
            JsonNode judgment = objectMapper.reader()
                    .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .readTree(normalize(raw));
            List<String> errors =
                    CurriculumGenerationSchema.validate(judgment);
            if (!errors.isEmpty()) {
                return new ConceptJudgment(false, List.of());
            }
            boolean relevant = judgment.path("relevante").asBoolean(false);
            List<String> descriptions = new ArrayList<>();
            if (relevant) {
                for (JsonNode item : judgment.path("contenido")) {
                    String description = item.asText().trim();
                    if (!description.isBlank()
                            && !CurriculumTextPolicy.isInstructionOrQuestion(
                                    description)) {
                        descriptions.add(description);
                    }
                }
            }
            return new ConceptJudgment(relevant && !descriptions.isEmpty(),
                    descriptions);
        } catch (AiModelClient.ProviderException exception) {
            throw exception;
        } catch (RuntimeException exception) {
            return new ConceptJudgment(false, List.of());
        }
    }

    private String normalize(String raw) {
        if (raw == null) {
            return "";
        }
        return raw
                .replace('\u2018', '"')
                .replace('\u2019', '"')
                .replace('\u201C', '"')
                .replace('\u201D', '"')
                .replace('\u00A0', ' ')
                .replace("```json", "")
                .replace("```", "")
                .trim();
    }

    record ConceptJudgment(
            boolean relevante,
            List<String> contenido) {
    }
}
