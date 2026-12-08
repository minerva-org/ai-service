package com.minerva.aiservice.service;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.multipart.MultipartFile;

import com.minerva.aiservice.dto.CurriculumGenerationRequest;
import com.minerva.aiservice.dto.CurriculumGenerationResponse;
import com.minerva.aiservice.dto.DocumentExtractionResponse;
import com.minerva.aiservice.dto.QuizGenerationRequest;
import com.minerva.aiservice.dto.QuizGenerationResponse;
import com.minerva.aiservice.dto.TaskDtos;
import com.minerva.aiservice.service.QuizGenerationService;

import tools.jackson.databind.ObjectMapper;

class TaskStoreServiceTest {
    private CurriculumGenerationService curriculumService;
    private QuizGenerationService quizService;
    private DocumentExtractionService documentExtractionService;
    private TaskStoreService store;
    private ObjectMapper mapper;

    @BeforeEach
    void setUp() {
        mapper = new ObjectMapper();
        curriculumService = mock(CurriculumGenerationService.class);
        quizService = mock(QuizGenerationService.class);
        documentExtractionService = mock(DocumentExtractionService.class);
        store = new TaskStoreService(
                curriculumService,
                quizService,
                documentExtractionService,
                mapper);
    }

    @AfterEach
    void tearDown() {
        store.destroy();
    }

    @Test
    void rejectsNullRequest() {
        assertThrows(
                TaskStoreService.InvalidTaskRequestException.class,
                () -> store.create(null));
    }

    @Test
    void rejectsUnsupportedTaskType() {
        var request = new TaskDtos.CreateRequest(
                "GENERAR_PREGUNTAS",
                mapper.createObjectNode());

        assertThrows(
                TaskStoreService.InvalidTaskRequestException.class,
                () -> store.create(request));
    }

    @Test
    void rejectsMissingArbol() {
        var datos = mapper.createObjectNode();
        datos.put("grupoId", "GRP-1");
        var request = new TaskDtos.CreateRequest(
                "CURRICULUM_GENERATE",
                datos);

        assertThrows(
                TaskStoreService.InvalidTaskRequestException.class,
                () -> store.create(request));
    }

    @Test
    void rejectsMissingGrupoId() {
        var datos = mapper.createObjectNode();
        var arbol = datos.putObject("arbol");
        arbol.put("tipo", "materia");
        arbol.put("nombre", "Materia");
        arbol.putArray("hijos");
        var request = new TaskDtos.CreateRequest(
                "CURRICULUM_GENERATE",
                datos);

        assertThrows(
                TaskStoreService.InvalidTaskRequestException.class,
                () -> store.create(request));
    }

    @Test
    void acceptsValidTaskAndCompletesAsynchronously() throws Exception {
        var arbol = mapper.createObjectNode();
        arbol.put("tipo", "materia");
        arbol.put("nombre", "Materia");
        arbol.putArray("hijos");

        var datos = mapper.createObjectNode();
        datos.put("grupoId", "GRP-1");
        datos.set("arbol", arbol);
        datos.putArray("fuentes");
        datos.putArray("fuentesProcesadas");
        datos.put("modoFusion", "conservadora");

        var response = new CurriculumGenerationResponse(
                "GRP-1",
                false,
                arbol,
                List.of(),
                List.of(),
                List.of(),
                List.of());
        when(curriculumService.generate(
                any(CurriculumGenerationRequest.class),
                any(Consumer.class)))
                .thenReturn(response);

        var created = store.create(new TaskDtos.CreateRequest(
                "CURRICULUM_GENERATE",
                datos));

        assertNotNull(created.tareaId());
        assertThrows(
                TaskStoreService.TaskNotFoundException.class,
                () -> store.get("missing"));

        TaskDtos.StatusResponse status = null;
        for (int i = 0; i < 200; i++) {
            status = store.get(created.tareaId());
            if ("COMPLETADA".equals(status.estado())
                    || "ERROR".equals(status.estado())) {
                break;
            }
            TimeUnit.MILLISECONDS.sleep(25);
        }

        assertEquals("COMPLETADA", status.estado());
        assertEquals("Generacion terminada", status.progreso());
    }

    @Test
    void marksFatalGenerationResponseAsError() throws Exception {
        var arbol = mapper.createObjectNode();
        arbol.put("tipo", "materia");
        arbol.put("nombre", "Materia");
        arbol.putArray("hijos");

        var datos = mapper.createObjectNode();
        datos.put("grupoId", "GRP-1");
        datos.set("arbol", arbol);
        datos.putArray("fuentes");
        datos.putArray("fuentesProcesadas");

        var response = new CurriculumGenerationResponse(
                "GRP-1",
                false,
                arbol,
                List.of(),
                List.of(),
                List.of(),
                List.of(new CurriculumGenerationResponse.ErrorDetalle(
                        "FUENTE_SIN_CONTENIDO",
                        "No se pudo obtener contenido utilizable.",
                        true)));
        when(curriculumService.generate(
                any(CurriculumGenerationRequest.class),
                any(Consumer.class)))
                .thenReturn(response);

        var created = store.create(new TaskDtos.CreateRequest(
                "CURRICULUM_GENERATE",
                datos));

        TaskDtos.StatusResponse status = null;
        for (int i = 0; i < 200; i++) {
            status = store.get(created.tareaId());
            if ("ERROR".equals(status.estado())) {
                break;
            }
            TimeUnit.MILLISECONDS.sleep(25);
        }

        assertEquals("ERROR", status.estado());
        assertEquals(
                "No se pudo obtener contenido utilizable.",
                status.error());
        assertEquals(null, status.resultado());
    }

    @Test
    void preservesErrorStatusWhenGenerationFails() throws Exception {
        var arbol = mapper.createObjectNode();
        arbol.put("tipo", "materia");
        arbol.put("nombre", "Materia");
        arbol.putArray("hijos");

        var datos = mapper.createObjectNode();
        datos.put("grupoId", "GRP-1");
        datos.set("arbol", arbol);
        datos.putArray("fuentes");
        datos.putArray("fuentesProcesadas");

        when(curriculumService.generate(
                any(CurriculumGenerationRequest.class),
                any(Consumer.class)))
                .thenThrow(new IllegalStateException("Ollama no disponible"));

        var created = store.create(new TaskDtos.CreateRequest(
                "CURRICULUM_GENERATE",
                datos));

        TaskDtos.StatusResponse status = null;
        for (int i = 0; i < 200; i++) {
            status = store.get(created.tareaId());
            if ("ERROR".equals(status.estado())) {
                break;
            }
            TimeUnit.MILLISECONDS.sleep(25);
        }

        assertEquals("ERROR", status.estado());
        assertEquals(UserFacingErrors.UNEXPECTED, status.error());
        assertFalse(status.error().contains("Ollama"));
        assertEquals(null, status.resultado());
    }

    @Test
    void showsFriendlyMessageWhenProviderIsUnavailable() throws Exception {
        var arbol = mapper.createObjectNode();
        arbol.put("id", "MAT-1");
        arbol.put("tipo", "materia");
        arbol.put("nombre", "Materia");
        arbol.putArray("hijos");
        var datos = mapper.createObjectNode();
        datos.put("grupoId", "GRP-1");
        datos.set("arbol", arbol);
        datos.putArray("fuentes");
        datos.putArray("fuentesProcesadas");
        when(curriculumService.generate(
                any(CurriculumGenerationRequest.class),
                any(Consumer.class)))
                .thenThrow(new AiModelClient.ProviderRequestException(
                        401, new RuntimeException("invalid x-api-key")));

        var created = store.create(new TaskDtos.CreateRequest(
                "CURRICULUM_GENERATE", datos));
        TaskDtos.StatusResponse status = null;
        for (int i = 0; i < 200; i++) {
            status = store.get(created.tareaId());
            if ("ERROR".equals(status.estado())) {
                break;
            }
            TimeUnit.MILLISECONDS.sleep(25);
        }

        assertEquals(UserFacingErrors.REJECTED, status.error());
        assertFalse(status.error().contains("401"));
        assertFalse(status.error().contains("x-api-key"));
    }

    @Test
    void acceptsQuizTaskAndGeneratesFromEligibleConceptContent() throws Exception {
        var arbol = mapper.createObjectNode();
        arbol.put("tipo", "materia");
        arbol.put("nombre", "Materia");
        var unidad = arbol.putArray("hijos").addObject();
        unidad.put("tipo", "unidad");
        unidad.put("nombre", "Unidad");
        var tema = unidad.putArray("hijos").addObject();
        tema.put("tipo", "tema");
        tema.put("nombre", "Tema");
        var concepto = tema.putArray("hijos").addObject();
        concepto.put("id", "concept-1");
        concepto.put("tipo", "concepto");
        concepto.put("nombre", "Concepto");
        concepto.putArray("contenido")
                .addObject()
                .put("descripcion", "Contenido verificable.");

        var datos = mapper.createObjectNode();
        datos.put("prompt", "Genera 10 preguntas.");
        datos.set("arbol", arbol);

        var response = new QuizGenerationResponse(
                List.of(new QuizGenerationResponse.QuestionDTO(
                        "concept-1",
                        "Concepto",
                        "Pregunta generada.",
                        "Contenido verificable.",
                        List.of(
                                new QuizGenerationResponse.OptionDTO(
                                        "Correcta", true),
                                new QuizGenerationResponse.OptionDTO(
                                        "Distractor", false)))));
        when(quizService.generate(any(QuizGenerationRequest.class), any()))
                .thenReturn(response);

        var created = store.create(new TaskDtos.CreateRequest(
                "QUIZ_GENERATE",
                datos));

        TaskDtos.StatusResponse status = null;
        for (int i = 0; i < 200; i++) {
            status = store.get(created.tareaId());
            if ("COMPLETADA".equals(status.estado())
                    || "ERROR".equals(status.estado())) {
                break;
            }
            TimeUnit.MILLISECONDS.sleep(25);
        }

        assertEquals("COMPLETADA", status.estado());
        assertEquals("Preguntas generadas", status.progreso());
        assertNotNull(status.resultado());
    }

    @Test
    void createsQuizTaskFromCurriculumCatalogShape() {
        var datos = mapper.createObjectNode();
        datos.put("prompt", "Genera una pregunta.");
        var arbol = datos.putObject("arbol");
        arbol.put("idGrupo", "grupo-1");
        var unidad = arbol.putArray("unidades").addObject();
        unidad.put("id", "unidad-1");
        unidad.put("nombre", "Unidad");
        var tema = unidad.putArray("temas").addObject();
        tema.put("id", "tema-1");
        tema.put("nombre", "Tema");
        var concepto = tema.putArray("conceptos").addObject();
        concepto.put("id", "concepto-1");
        concepto.put("nombre", "Concepto");
        concepto.putArray("contenidos")
                .addObject()
                .put("descripcion", "Contenido verificable.");

        var response = new QuizGenerationResponse(
                List.of(new QuizGenerationResponse.QuestionDTO(
                        "concepto-1",
                        "Concepto",
                        "Pregunta generada.",
                        "Contenido verificable.",
                        List.of(
                                new QuizGenerationResponse.OptionDTO(
                                        "Correcta", true),
                                new QuizGenerationResponse.OptionDTO(
                                        "Distractor", false)))));
        when(quizService.generate(any(QuizGenerationRequest.class), any()))
                .thenReturn(response);

        var created = store.create(new TaskDtos.CreateRequest(
                "QUIZ_GENERATE",
                datos));

        assertNotNull(created.tareaId());
    }

    @Test
    void quizTaskKeepsUnitNumberTopicAndConceptsWithoutContent() throws Exception {
        var datos = mapper.createObjectNode();
        datos.put("prompt", "Quiz de la unidad 3.");
        var arbol = datos.putObject("arbol");
        var unidad = arbol.putArray("unidades").addObject();
        unidad.put("id", "u-3");
        unidad.put("nombre", "Estructuras");
        unidad.put("numero", 3);
        var tema = unidad.putArray("temas").addObject();
        tema.put("id", "t-1");
        tema.put("nombre", "Pilas");
        var conceptos = tema.putArray("conceptos");
        var conContenido = conceptos.addObject();
        conContenido.put("id", "c-1");
        conContenido.put("nombre", "Push");
        conContenido.putArray("contenidos").addObject().put("descripcion", "Inserta en la cima.");
        var sinContenido = conceptos.addObject();
        sinContenido.put("id", "c-2");
        sinContenido.put("nombre", "Pop");
        sinContenido.putArray("contenidos");

        var captured = new java.util.concurrent.atomic.AtomicReference<QuizGenerationRequest>();
        var done = new CountDownLatch(1);
        when(quizService.generate(any(QuizGenerationRequest.class), any()))
                .thenAnswer(invocation -> {
                    captured.set(invocation.getArgument(0));
                    done.countDown();
                    return new QuizGenerationResponse(List.of());
                });

        store.create(new TaskDtos.CreateRequest("QUIZ_GENERATE", datos));
        assertTrue(done.await(5, TimeUnit.SECONDS));

        var concepts = captured.get().concepts();
        assertEquals(2, concepts.size());
        assertEquals(3, concepts.get(0).unidadNumero());
        assertEquals("Pilas", concepts.get(0).temaNombre());
        assertEquals(1, concepts.get(0).temaNumero());
        assertFalse(concepts.get(1).hasContent());
    }

    @Test
    void deleteMakesTaskUnavailable() {
        var datos = mapper.createObjectNode();
        var arbol = datos.putObject("arbol");
        arbol.put("tipo", "materia");
        arbol.put("nombre", "Materia");
        arbol.putArray("hijos");
        datos.put("grupoId", "GRP-1");
        datos.putArray("fuentes");
        datos.putArray("fuentesProcesadas");

        var created = store.create(new TaskDtos.CreateRequest(
                "CURRICULUM_GENERATE",
                datos));
        store.delete(created.tareaId());

        assertThrows(
                TaskStoreService.TaskNotFoundException.class,
                () -> store.get(created.tareaId()));
    }

    // Tomcat borra el temporal del multipart al responder; la tarea debe usar su propia copia.
    @Test
    void documentExtractionDoesNotDependOnTheRequestFileAfterResponding() throws Exception {
        AtomicBoolean requestFinished = new AtomicBoolean(false);
        MultipartFile requestFile = new MockMultipartFile(
                "file", "plan.pdf", "application/pdf", new byte[]{1, 2, 3}) {
            @Override
            public byte[] getBytes() throws IOException {
                if (requestFinished.get()) {
                    throw new IOException("temporal eliminado");
                }
                return super.getBytes();
            }
        };
        CountDownLatch release = new CountDownLatch(1);
        when(documentExtractionService.extract(any(MultipartFile.class), any(Consumer.class)))
                .thenAnswer(invocation -> {
                    release.await(5, TimeUnit.SECONDS);
                    MultipartFile received = invocation.getArgument(0);
                    assertArrayEquals(new byte[]{1, 2, 3}, received.getBytes());
                    return new DocumentExtractionResponse(List.of());
                });

        var created = store.createDocumentExtraction(requestFile);
        requestFinished.set(true);
        release.countDown();

        assertEquals("COMPLETADA", awaitFinished(created.tareaId()).estado());
    }

    @Test
    void marksTaskAsErrorWhenItThrowsAnError() throws Exception {
        var datos = mapper.createObjectNode();
        var arbol = datos.putObject("arbol");
        arbol.put("tipo", "materia");
        arbol.put("nombre", "Materia");
        arbol.putArray("hijos");
        datos.put("grupoId", "GRP-1");
        datos.putArray("fuentes");
        datos.putArray("fuentesProcesadas");
        when(curriculumService.generate(
                any(CurriculumGenerationRequest.class),
                any(Consumer.class)))
                .thenThrow(new StackOverflowError());

        var created = store.create(new TaskDtos.CreateRequest(
                "CURRICULUM_GENERATE", datos));

        assertEquals("ERROR", awaitFinished(created.tareaId()).estado());
    }

    @Test
    void cancellingARunningExtractionFreesTheServiceForTheNextTask() throws Exception {
        MockMultipartFile upload = new MockMultipartFile(
                "file", "plan.pdf", "application/pdf", new byte[]{1});
        CountDownLatch running = new CountDownLatch(1);
        CountDownLatch interrupted = new CountDownLatch(1);
        when(documentExtractionService.extract(any(MultipartFile.class), any(Consumer.class)))
                .thenAnswer(invocation -> {
                    running.countDown();
                    try {
                        Thread.sleep(30_000);
                    } catch (InterruptedException exception) {
                        interrupted.countDown();
                        Thread.currentThread().interrupt();
                        throw new CancellationException("Tarea cancelada.");
                    }
                    return new DocumentExtractionResponse(List.of());
                })
                .thenReturn(new DocumentExtractionResponse(List.of()));

        var first = store.createDocumentExtraction(upload);
        assertTrue(running.await(5, TimeUnit.SECONDS));
        store.delete(first.tareaId());

        assertTrue(interrupted.await(5, TimeUnit.SECONDS));
        assertThrows(TaskStoreService.TaskNotFoundException.class,
                () -> store.get(first.tareaId()));
        var second = store.createDocumentExtraction(upload);
        assertEquals("COMPLETADA", awaitFinished(second.tareaId()).estado());
    }

    private TaskDtos.StatusResponse awaitFinished(String tareaId) throws InterruptedException {
        TaskDtos.StatusResponse status = null;
        for (int i = 0; i < 200; i++) {
            status = store.get(tareaId);
            if ("COMPLETADA".equals(status.estado()) || "ERROR".equals(status.estado())) {
                return status;
            }
            TimeUnit.MILLISECONDS.sleep(25);
        }
        return status;
    }
}
