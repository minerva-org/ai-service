package com.minerva.aiservice.service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import com.minerva.aiservice.dto.QuizGenerationRequest;
import com.minerva.aiservice.dto.QuizGenerationRequest.ConceptInput;
import com.minerva.aiservice.dto.QuizGenerationResponse;
import com.minerva.aiservice.dto.QuizGenerationResponse.QuestionDTO;
import com.minerva.aiservice.service.QuizCoveragePlanner.QuizPlan;
import com.minerva.aiservice.service.QuizIterativeGenerator.ProgressSink;
import com.minerva.aiservice.service.QuizProgress.Etapa;
import com.minerva.aiservice.service.QuizRequestInterpreter.QuizSpec;

import tools.jackson.databind.ObjectMapper;

import jakarta.validation.Validator;

/**
 * Genera un quiz "on rails" en cuatro etapas:
 * <ol>
 *   <li>interpretar cuántas preguntas y de qué parte del currículo;</li>
 *   <li>planear cuántas preguntas tocan a cada subtema según su contenido;</li>
 *   <li>generar iterativamente, subtema por subtema, hasta cumplir el plan;</li>
 *   <li>verificar contra la especificación y corregir lo que falle.</li>
 * </ol>
 * El modelo solo resuelve tareas acotadas; cantidades, cobertura y validación
 * las controla este servicio.
 */
@Service
public class QuizGenerationService {

    private static final Logger LOGGER =
            Logger.getLogger(QuizGenerationService.class.getName());

    private final QuizRequestInterpreter interpreter;
    private final QuizIterativeGenerator generator;
    private final QuizSpecificationReviewer reviewer;
    private final PromptScopeGuard scopeGuard;

    /** Sin juez: solo reglas deterministas en la etapa 4. */
    public QuizGenerationService(
            AiModelClient aiModelClient,
            ObjectMapper objectMapper,
            Validator validator) {
        this(aiModelClient, objectMapper, validator, null, ModelCallRetry.none());
    }

    @Autowired
    public QuizGenerationService(
            AiModelClient aiModelClient,
            ObjectMapper objectMapper,
            Validator validator,
            JudgeModelClientProvider judgeProvider,
            @Value("${ai.quiz.answer-review-enabled:true}") boolean answerReviewEnabled) {
        this(aiModelClient, objectMapper, validator,
                answerReviewEnabled && judgeProvider != null ? judgeProvider.get() : null,
                ModelCallRetry.standard());
    }

    QuizGenerationService(
            AiModelClient aiModelClient,
            ObjectMapper objectMapper,
            Validator validator,
            AiModelClient judge,
            ModelCallRetry retry) {
        QuizQuestionValidator questionValidator = new QuizQuestionValidator(validator);
        this.scopeGuard = new PromptScopeGuard(aiModelClient, objectMapper, retry);
        this.interpreter = new QuizRequestInterpreter(aiModelClient, objectMapper, retry);
        this.generator = new QuizIterativeGenerator(
                aiModelClient, objectMapper, retry, questionValidator);
        this.reviewer = new QuizSpecificationReviewer(
                judge, objectMapper, retry, questionValidator, generator);
    }

    public QuizGenerationResponse generate(QuizGenerationRequest request) {
        return generate(request, progress -> { });
    }

    public QuizGenerationResponse generate(
            QuizGenerationRequest request,
            Consumer<QuizProgress> progress) {
        List<String> warnings = new ArrayList<>();
        ProgressSink sink = (etapa, mensaje, actual, total) ->
                progress.accept(new QuizProgress(etapa, mensaje, actual, total, warnings));

        // 0. Protección: la solicitud debe ser sobre preguntas del currículo.
        sink.report(Etapa.INTERPRETANDO, "Validando la solicitud", null, null);
        scopeGuard.exigir(PromptScopeGuard.Dominio.QUIZ, request.prompt(), temario(request.concepts()));

        // 1. Interpretación.
        sink.report(Etapa.INTERPRETANDO, "Interpretando la solicitud", null, null);
        QuizSpec spec = interpreter.interpret(request);
        warnings.addAll(spec.advertencias());
        sink.report(Etapa.INTERPRETANDO,
                spec.cantidadExplicita()
                        ? "Se " + (spec.total() == 1 ? "pidió 1 pregunta" : "pidieron " + spec.total() + " preguntas")
                                + " de " + spec.descripcionAlcance()
                        : "Sin cantidad indicada: hasta " + spec.total() + " preguntas de "
                                + spec.descripcionAlcance() + ", según el contenido disponible",
                null, spec.total());

        // 2. Plan de cobertura.
        QuizPlan plan = QuizCoveragePlanner.plan(spec);
        warnings.addAll(plan.advertencias());
        if (plan.planificadas() == 0) {
            throw new InsufficientQuizContentException(
                    "No hay contenido suficiente para generar preguntas de "
                            + spec.descripcionAlcance()
                            + ". Agrega fuentes o contenido a sus subtemas e intenta de nuevo.");
        }
        long topics = plan.asignados().stream().map(slot -> slot.concept.temaKey()).distinct().count();
        sink.report(Etapa.PLANIFICANDO,
                "Plan: " + plan.planificadas() + " preguntas en "
                        + plan.asignados().size() + " subtemas de " + topics
                        + (topics == 1 ? " tema" : " temas"),
                0, plan.planificadas());

        // 3. Generación iterativa.
        QuizIterativeGenerator.Result generated = generator.generate(
                plan, request.prompt(), request.context(), sink);
        warnings.addAll(generated.advertencias());

        // 4. Revisión y correcciones.
        QuizSpecificationReviewer.Review review = reviewer.review(
                generated.questions(), plan, request.prompt(), request.context(), sink);
        warnings.addAll(review.advertencias());

        List<QuestionDTO> questions = review.questions();
        if (questions.isEmpty()) {
            throw new AiModelClient.InvalidModelResponseException(
                    "No valid quiz questions remained after validation.");
        }
        // Sin cantidad pedida, lo "solicitado" es lo que el contenido permitió planear:
        // así el cliente no reporta un faltante que el docente nunca pidió.
        QuizGenerationResponse.Resumen resumen = new QuizGenerationResponse.Resumen(
                spec.cantidadExplicita() ? spec.solicitadas() : plan.planificadas(),
                plan.planificadas(),
                questions.size(),
                spec.limiteAplicado(),
                List.copyOf(warnings),
                distribution(spec, generated.planificadasPorConcepto(), questions));
        LOGGER.log(Level.INFO,
                "QUIZ_GENERACION_OK: solicitadas={0}, planificadas={1}, generadas={2}, advertencias={3}",
                new Object[]{spec.solicitadas(), plan.planificadas(),
                        questions.size(), warnings.size()});
        return new QuizGenerationResponse(questions, resumen);
    }

    private static List<QuizGenerationResponse.Distribucion> distribution(
            QuizSpec spec,
            Map<String, Integer> planned,
            List<QuestionDTO> questions) {
        Map<String, Integer> generated = new LinkedHashMap<>();
        questions.forEach(question -> generated.merge(question.conceptId(), 1, Integer::sum));
        List<QuizGenerationResponse.Distribucion> rows = new ArrayList<>();
        for (ConceptInput concept : spec.alcance()) {
            int plannedCount = planned.getOrDefault(concept.id(), 0);
            int generatedCount = generated.getOrDefault(concept.id(), 0);
            if (plannedCount == 0 && generatedCount == 0) {
                continue;
            }
            rows.add(new QuizGenerationResponse.Distribucion(
                    concept.unidadNumero(),
                    concept.unidadNombre(),
                    concept.temaNombre(),
                    concept.id(),
                    concept.name(),
                    plannedCount,
                    generatedCount));
        }
        return rows;
    }

    /** El alcance pedido no tiene contenido con el cual preguntar. */
    public static class InsufficientQuizContentException extends RuntimeException {
        public InsufficientQuizContentException(String message) {
            super(message);
        }
    }

    /** Temario compacto (unidad › tema: subtemas) para que el guardia juzgue la relación del tema. */
    static String temario(List<ConceptInput> concepts) {
        Map<String, List<String>> byTopic = new LinkedHashMap<>();
        for (ConceptInput concept : concepts) {
            String unidad = concept.unidadNumero() != null
                    ? "Unidad " + concept.unidadNumero() + (concept.unidadNombre() == null ? "" : " " + concept.unidadNombre())
                    : (concept.unidadNombre() == null ? "" : concept.unidadNombre());
            String tema = concept.temaNombre() == null ? "" : concept.temaNombre();
            String key = (unidad + " › " + tema).replaceAll("^ › | › $", "").trim();
            byTopic.computeIfAbsent(key, ignored -> new ArrayList<>()).add(concept.name());
        }
        StringBuilder builder = new StringBuilder("Temario del grupo:\n");
        byTopic.forEach((key, names) -> builder.append("- ").append(key.isBlank() ? "General" : key)
                .append(": ").append(String.join(", ", names)).append('\n'));
        return builder.toString();
    }
}
