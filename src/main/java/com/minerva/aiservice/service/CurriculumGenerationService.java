package com.minerva.aiservice.service;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import com.minerva.aiservice.dto.CurriculumGenerationRequest;
import com.minerva.aiservice.dto.CurriculumGenerationResponse;

import lombok.RequiredArgsConstructor;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Service
@RequiredArgsConstructor
public class CurriculumGenerationService {
    private static final Logger LOGGER =
            Logger.getLogger(CurriculumGenerationService.class.getName());

    private final AiModelClient aiModelClient;
    private final ObjectMapper objectMapper;

    public CurriculumGenerationResponse generate(
            CurriculumGenerationRequest request,
            MultipartFile[] files) {
        return generate(request, files, progress -> {});
    }

    public CurriculumGenerationResponse generate(
            CurriculumGenerationRequest request,
            MultipartFile[] files,
            Consumer<String> progress) {
        if (request == null
                || request.arbol() == null
                || !request.arbol().isObject()) {
            throw new InvalidCurriculumTreeException(
                    "El arbol curricular temporal no es valido.");
        }
        List<String> treeErrors =
                CurriculumGenerationSchema.validateTree(request.arbol());
        if (!treeErrors.isEmpty()) {
            throw new InvalidCurriculumTreeException(
                    "El arbol curricular temporal no cumple el contrato.",
                    treeErrors);
        }

        CurriculumConceptJudge judge =
                new CurriculumConceptJudge(aiModelClient, objectMapper);
        CurriculumContentMerger merger =
                new CurriculumContentMerger(objectMapper);
        Map<String, List<CurriculumGenerationRequest.CorrelacionRag>>
                matchesByConcept =
                        CurriculumCorrelationResolver.groupByConcept(
                                request.correlacionesRag());
        List<CurriculumConcept> concepts =
                CurriculumConceptTraversal.collect(request.arbol());
        List<CurriculumContentMerger.CurriculumConceptUpdate> updates =
                new ArrayList<>();
        Set<String> acceptedDocumentIds = new LinkedHashSet<>();

        LOGGER.log(Level.INFO,
                "CORRELACIONES_ENTRANTES: total={0}, conceptosConCorrelacion={1}",
                new Object[]{request.correlacionesRag().size(),
                        matchesByConcept.size()});

        int reviewed = 0;
        int relevant = 0;
        int position = 0;
        for (CurriculumConcept concept : concepts) {
            position++;
            List<CurriculumGenerationRequest.CorrelacionRag> matches =
                    CurriculumCorrelationResolver.matchesForConcept(
                            concept,
                            matchesByConcept);
            if (matches.isEmpty()) {
                progress.accept(
                        "Verificando [" + concept.name() + "] "
                                + position + "/" + concepts.size()
                                + " — sin fuente cercana");
                continue;
            }
            reviewed++;
            progress.accept(
                    "Verificando [" + concept.name() + "] "
                            + position + "/" + concepts.size()
                            + " con su fuente mas cercana");
            CurriculumConceptJudge.ConceptJudgment judgment =
                    judge.judge(concept, matches);
            if (!judgment.relevante()) {
                continue;
            }
            relevant++;
            updates.add(
                    new CurriculumContentMerger.CurriculumConceptUpdate(
                            concept.id(),
                            judgment.contenido()));
            for (CurriculumGenerationRequest.CorrelacionRag match : matches) {
                acceptedDocumentIds.add(match.documentoId());
            }
            LOGGER.log(Level.INFO,
                    "JUICIO_CONCEPTO: conceptoId={0}, relevante=true, contenidos={1}",
                    new Object[]{concept.id(), judgment.contenido().size()});
        }

        CurriculumContentMerger.MergeResult mergeResult =
                merger.addConceptContents(request.arbol(), updates);
        List<CurriculumGenerationResponse.FuenteResultado> sourceResults =
                buildSourceResults(request, acceptedDocumentIds,
                        mergeResult.contenidosAgregados());
        List<CurriculumGenerationResponse.FuenteProcesada> processedSources =
                mergeProcessed(request.fuentesProcesadas(),
                        acceptedDocumentIds,
                        request);

        LOGGER.log(Level.INFO,
                "ALIMENTACION_CONCEPTOS: conceptosTotales={0}, conceptosRevisados={1}, conceptosRelevantes={2}, contenidos={3}",
                new Object[]{concepts.size(), reviewed, relevant,
                        mergeResult.contenidosAgregados()});
        if (mergeResult.contenidosAgregados() == 0) {
            return new CurriculumGenerationResponse(
                    request.grupoId(),
                    false,
                    mergeResult.arbol(),
                    sourceResults,
                    processedSources,
                    List.of(),
                    List.of(new CurriculumGenerationResponse.ErrorDetalle(
                            "SIN_INFORMACION_RELEVANTE",
                            "El fragmento mas cercano no fue relevante para los conceptos.",
                            true)));
        }
        return new CurriculumGenerationResponse(
                request.grupoId(),
                false,
                mergeResult.arbol(),
                sourceResults,
                processedSources,
                List.of(),
                List.of());
    }

    private List<CurriculumGenerationResponse.FuenteResultado>
            buildSourceResults(
                    CurriculumGenerationRequest request,
                    Set<String> acceptedDocumentIds,
                    int contentCount) {
        List<CurriculumGenerationResponse.FuenteResultado> result =
                new ArrayList<>();
        for (CurriculumGenerationRequest.FuenteNueva source :
                request.fuentes()) {
            if (!acceptedDocumentIds.contains(source.documentoId())) {
                continue;
            }
            result.add(new CurriculumGenerationResponse.FuenteResultado(
                    source.documentoId(),
                    source.checksumSha256(),
                    "procesada",
                    0,
                    contentCount,
                    null));
        }
        return result;
    }

    private List<CurriculumGenerationResponse.FuenteProcesada>
            mergeProcessed(
                    List<CurriculumGenerationRequest.FuenteProcesada> existing,
                    Set<String> acceptedDocumentIds,
                    CurriculumGenerationRequest request) {
        LinkedHashSet<String> keys = new LinkedHashSet<>();
        List<CurriculumGenerationResponse.FuenteProcesada> result =
                new ArrayList<>();
        for (CurriculumGenerationRequest.FuenteProcesada source : existing) {
            String key = source.documentoId() + ":" + source.checksumSha256();
            if (keys.add(key)) {
                result.add(new CurriculumGenerationResponse.FuenteProcesada(
                        source.documentoId(),
                        source.checksumSha256()));
            }
        }
        for (CurriculumGenerationRequest.FuenteNueva source : request.fuentes()) {
            if (!acceptedDocumentIds.contains(source.documentoId())) {
                continue;
            }
            String key = source.documentoId() + ":" + source.checksumSha256();
            if (keys.add(key)) {
                result.add(new CurriculumGenerationResponse.FuenteProcesada(
                        source.documentoId(),
                        source.checksumSha256()));
            }
        }
        return List.copyOf(result);
    }

    public static class InvalidCurriculumTreeException extends RuntimeException {
        private final List<String> validationErrors;

        public InvalidCurriculumTreeException(String message) {
            this(message, List.of());
        }

        public InvalidCurriculumTreeException(
                String message,
                List<String> validationErrors) {
            super(message);
            this.validationErrors = List.copyOf(validationErrors);
        }

        public List<String> getValidationErrors() {
            return validationErrors;
        }
    }

}
