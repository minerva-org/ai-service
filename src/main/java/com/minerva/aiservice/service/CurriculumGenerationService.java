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
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;

import com.minerva.aiservice.dto.CurriculumGenerationRequest;
import com.minerva.aiservice.dto.CurriculumGenerationResponse;

import tools.jackson.databind.ObjectMapper;

@Service
public class CurriculumGenerationService {
    private static final Logger LOGGER =
            Logger.getLogger(CurriculumGenerationService.class.getName());

    private final AiModelClient judgeModelClient;
    private final ObjectMapper objectMapper;
    private final ModelCallRetry retry;
    private final int judgeConcurrency;

    /** Constructor sin reintentos ni espera, para pruebas. */
    public CurriculumGenerationService(
            AiModelClient judgeModelClient,
            ObjectMapper objectMapper) {
        this(judgeModelClient, objectMapper, ModelCallRetry.none(), 4);
    }

    @Autowired
    public CurriculumGenerationService(
            JudgeModelClientProvider judgeModelClientProvider,
            ObjectMapper objectMapper,
            @Value("${ai.curriculum.judge-concurrency:0}")
            int judgeConcurrency) {
        this(judgeModelClientProvider.get(),
                objectMapper,
                ModelCallRetry.standard(),
                judgeConcurrency);
    }

    private CurriculumGenerationService(
            AiModelClient judgeModelClient,
            ObjectMapper objectMapper,
            ModelCallRetry retry,
            int judgeConcurrency) {
        this.judgeModelClient = judgeModelClient;
        this.objectMapper = objectMapper;
        this.retry = retry;
        this.judgeConcurrency = judgeConcurrency;
    }

    private static final int DEFAULT_CONCURRENCY = 4;

    /**
     * Con slots informados (llama.cpp) se usan todos, salvo que el tope
     * configurado sea menor; sin ellos se usa el tope o el valor por defecto.
     * Un tope de 0 significa automático.
     */
    static int effectiveConcurrency(int configuredCap, java.util.OptionalInt slots) {
        if (slots.isPresent()) {
            return configuredCap > 0
                    ? Math.min(configuredCap, slots.getAsInt())
                    : slots.getAsInt();
        }
        return configuredCap > 0 ? configuredCap : DEFAULT_CONCURRENCY;
    }

    public CurriculumGenerationResponse generate(
            CurriculumGenerationRequest request) {
        return generate(request, progress -> {});
    }

    public CurriculumGenerationResponse generate(
            CurriculumGenerationRequest request,
            Consumer<String> progress) {
        if (request == null
                || request.arbol() == null
                || !request.arbol().isObject()) {
            throw new InvalidCurriculumTreeException(
                    "la estructura de la materia temporal no es valido.");
        }
        List<String> treeErrors =
                CurriculumGenerationSchema.validateTree(request.arbol());
        if (!treeErrors.isEmpty()) {
            throw new InvalidCurriculumTreeException(
                    "la estructura de la materia temporal no cumple el contrato.",
                    treeErrors);
        }

        CurriculumConceptJudge judge =
                new CurriculumConceptJudge(judgeModelClient, objectMapper, retry);
        CurriculumContentMerger merger =
                new CurriculumContentMerger(objectMapper);
        Map<String, List<CurriculumGenerationRequest.CorrelacionRag>>
                matchesByConcept =
                        CurriculumCorrelationResolver.groupByConcept(
                                request.correlacionesRag());
        List<CurriculumConcept> concepts =
                CurriculumConceptTraversal.collect(request.arbol());
        int concurrency = effectiveConcurrency(
                judgeConcurrency, judgeModelClient.maxConcurrentRequests());

        LOGGER.log(Level.INFO,
                "CORRELACIONES_ENTRANTES: grupoId={0}, conceptos={1}, candidatos={2}, conceptosConCandidatos={3}, concurrencia={4}",
                new Object[]{request.grupoId(), concepts.size(),
                        request.correlacionesRag().size(),
                        matchesByConcept.size(), concurrency});

        long reviewStartedAt = System.nanoTime();
        List<ConceptReviewRunner.Outcome> outcomes =
                new ConceptReviewRunner(judge, concurrency)
                        .run(concepts, matchesByConcept, progress);
        LOGGER.log(Level.INFO,
                "REVISION_CONCEPTOS_COMPLETADA: grupoId={0}, conceptos={1}, concurrencia={2}, duracionMs={3}",
                new Object[]{request.grupoId(), concepts.size(), concurrency,
                        (System.nanoTime() - reviewStartedAt) / 1_000_000});

        List<CurriculumContentMerger.CurriculumConceptUpdate> updates =
                new ArrayList<>();
        Set<String> acceptedDocumentIds = new LinkedHashSet<>();
        int reviewed = 0;
        int relevant = 0;
        int failed = 0;
        RuntimeException firstFailure = null;
        for (ConceptReviewRunner.Outcome outcome : outcomes) {
            if (outcome.status() == ConceptReviewRunner.Status.FALLIDO) {
                failed++;
                if (firstFailure == null) {
                    firstFailure = outcome.failure();
                }
            } else if (outcome.status() == ConceptReviewRunner.Status.JUZGADO) {
                reviewed++;
                CurriculumConceptJudge.ConceptJudgment judgment = outcome.judgment();
                if (judgment.relevante()) {
                    relevant++;
                    updates.add(
                            new CurriculumContentMerger.CurriculumConceptUpdate(
                                    outcome.concept().id(),
                                    judgment.contenido()));
                    acceptedDocumentIds.add(judgment.fuente().documentoId());
                }
            }
        }
        if (reviewed == 0 && failed > 0) {
            LOGGER.log(Level.SEVERE,
                    "ALIMENTACION_ABORTADA: grupoId={0}, conceptosFallidos={1}",
                    new Object[]{request.grupoId(), failed});
            throw firstFailure;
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
                "ALIMENTACION_CONCEPTOS: grupoId={0}, conceptosTotales={1}, conceptosRevisados={2}, conceptosRelevantes={3}, conceptosFallidos={4}, contenidos={5}",
                new Object[]{request.grupoId(), concepts.size(), reviewed,
                        relevant, failed, mergeResult.contenidosAgregados()});

        List<CurriculumGenerationResponse.ErrorDetalle> errors = new ArrayList<>();
        if (mergeResult.contenidosAgregados() == 0) {
            errors.add(new CurriculumGenerationResponse.ErrorDetalle(
                    "SIN_INFORMACION_RELEVANTE",
                    "No encontramos en las fuentes información útil para los conceptos del currículo.",
                    true));
        }
        if (failed > 0) {
            errors.add(new CurriculumGenerationResponse.ErrorDetalle(
                    "CONCEPTOS_NO_REVISADOS",
                    "No pudimos revisar " + failed
                            + (failed == 1 ? " concepto" : " conceptos")
                            + " por un problema temporal. Puedes intentar generar de nuevo.",
                    true));
        }
        return new CurriculumGenerationResponse(
                request.grupoId(),
                false,
                mergeResult.arbol(),
                sourceResults,
                processedSources,
                List.of(),
                List.copyOf(errors));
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
