package com.minerva.aiservice.service;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;

import com.minerva.aiservice.dto.CurriculumGenerationRequest.CorrelacionRag;

/**
 * Revisa los conceptos con concurrencia limitada. El fallo de un concepto no
 * detiene a los demás; el orden de los resultados es el del árbol.
 */
final class ConceptReviewRunner {
    private static final Logger LOGGER =
            Logger.getLogger(ConceptReviewRunner.class.getName());

    enum Status { SIN_CANDIDATOS, JUZGADO, FALLIDO }

    record Outcome(
            CurriculumConcept concept,
            int position,
            Status status,
            CurriculumConceptJudge.ConceptJudgment judgment,
            RuntimeException failure) {
    }

    private final CurriculumConceptJudge judge;
    private final int parallelism;

    ConceptReviewRunner(CurriculumConceptJudge judge, int parallelism) {
        this.judge = judge;
        this.parallelism = Math.max(1, parallelism);
    }

    List<Outcome> run(
            List<CurriculumConcept> concepts,
            Map<String, List<CorrelacionRag>> matchesByConcept,
            Consumer<String> progress) {
        ExecutorService pool = Executors.newFixedThreadPool(parallelism, runnable -> {
            Thread thread = new Thread(runnable, "revision-concepto");
            thread.setDaemon(true);
            return thread;
        });
        try {
            List<Future<Outcome>> futures = new ArrayList<>();
            for (int index = 0; index < concepts.size(); index++) {
                int position = index + 1;
                CurriculumConcept concept = concepts.get(index);
                futures.add(pool.submit(() -> review(
                        position, concepts.size(), concept,
                        CurriculumCorrelationResolver.matchesForConcept(
                                concept, matchesByConcept),
                        progress)));
            }
            List<Outcome> outcomes = new ArrayList<>();
            for (Future<Outcome> future : futures) {
                outcomes.add(future.get());
            }
            return List.copyOf(outcomes);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new CancellationException("Generación cancelada.");
        } catch (ExecutionException exception) {
            if (exception.getCause() instanceof CancellationException cancelled) {
                throw cancelled;
            }
            throw new IllegalStateException(
                    "La revisión de conceptos terminó con un error inesperado.",
                    exception.getCause());
        } finally {
            pool.shutdownNow();
        }
    }

    private Outcome review(
            int position,
            int total,
            CurriculumConcept concept,
            List<CorrelacionRag> matches,
            Consumer<String> progress) {
        if (matches.isEmpty()) {
            LOGGER.log(Level.INFO,
                    "SIN_CANDIDATOS_CONCEPTO: posicion={0}, total={1}, conceptoId={2}, nombre={3}",
                    new Object[]{position, total, concept.id(), concept.name()});
            progress.accept("Verificando [" + concept.name() + "] "
                    + position + "/" + total + " — sin fuentes relacionadas");
            return new Outcome(concept, position, Status.SIN_CANDIDATOS, null, null);
        }
        progress.accept("Verificando [" + concept.name() + "] "
                + position + "/" + total + " con sus fuentes más cercanas");
        LOGGER.log(Level.INFO,
                "CONCEPTO_REVISION: posicion={0}, total={1}, conceptoId={2}, nombre={3}, ruta={4}, candidatos={5}",
                new Object[]{position, total, concept.id(), concept.name(),
                        concept.ruta(), matches.size()});
        try {
            return new Outcome(concept, position, Status.JUZGADO,
                    judge.judge(concept, matches), null);
        } catch (CancellationException cancelled) {
            throw cancelled;
        } catch (RuntimeException exception) {
            LOGGER.log(Level.WARNING,
                    "CONCEPTO_FALLIDO: posicion=" + position + ", conceptoId=" + concept.id()
                            + ", nombre=" + concept.name()
                            + ", tipoError=" + exception.getClass().getSimpleName()
                            + ", detalle=" + exception.getMessage(),
                    exception);
            return new Outcome(concept, position, Status.FALLIDO, null, exception);
        }
    }
}
