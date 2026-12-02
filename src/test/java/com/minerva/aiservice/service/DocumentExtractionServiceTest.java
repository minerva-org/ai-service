package com.minerva.aiservice.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;

import com.minerva.aiservice.dto.DocumentExtractionResponse;

import jakarta.validation.Validation;
import tools.jackson.databind.ObjectMapper;

class DocumentExtractionServiceTest {

    private final DocumentTextExtractor extractor = mock(DocumentTextExtractor.class);
    private final PdfTextExtractor pdfExtractor = mock(PdfTextExtractor.class);
    private final OllamaClient ollama = mock(OllamaClient.class);
    private final ObjectMapper mapper = new ObjectMapper();
    private DocumentExtractionService service;
    private final MockMultipartFile file = new MockMultipartFile(
            "file",
            "plan.pdf",
            "application/pdf",
            new byte[]{1});

    @BeforeEach
    void setUp() {
        service = new DocumentExtractionService(
                extractor,
                pdfExtractor,
                ollama,
                Validation.buildDefaultValidatorFactory().getValidator(),
                mapper);
        when(extractor.extract(file)).thenReturn("Unidad Algebra. Tema Ecuaciones.");
    }

    // Input: PDF con jerarquía válida.
    // Resultado esperado: devuelve unidad, tema y concepto sin propiedades adicionales.
    @Test
    void returnsValidatedHierarchy() {
        when(ollama.generateStructured(anyString(), anyString(), anyMap())).thenReturn("""
                {"units":[{"name":"Algebra","topics":[{"name":"Ecuaciones","concepts":[{"name":"Igualdad"}]}]}]}
                """);

        DocumentExtractionResponse result = service.extract(file);

        assertEquals(1, result.units().size());
        assertEquals("Algebra", result.units().get(0).name());
        assertEquals("Ecuaciones", result.units().get(0).topics().get(0).name());
        assertEquals("Igualdad",
                result.units().get(0).topics().get(0).concepts().get(0).name());
        verify(ollama).generateStructured(
                contains("unidad -> tema -> concepto"),
                contains("Unidad Algebra"),
                eq(DocumentExtractionSchema.schema()));
    }

    @Test
    void keepsNumberedUnitsAndRemovesPlaceholderNodes() {
        when(ollama.generateStructured(anyString(), anyString(), anyMap())).thenReturn("""
                {"units":[
                  {"name":"Unidad 1","topics":[
                    {"name":"Fundamentos","concepts":[
                      {"name":"Direcciones IP"},
                      {"name":"el primero"}
                    ]}
                  ]},
                  {"name":"Unidad 2","topics":[
                    {"name":"el tercer y cuarto","concepts":[
                      {"name":"Concepto ficticio"}
                    ]}
                  ]}
                ]}
                """);

        DocumentExtractionResponse result = service.extract(file);

        assertEquals(1, result.units().size());
        assertEquals("Unidad 1", result.units().get(0).name());
        assertEquals(1, result.units().get(0).topics().size());
        assertEquals("Direcciones IP",
                result.units().get(0).topics().get(0).concepts().get(0).name());
    }

    @Test
    void preservesEveryUnitTopicAndConceptInTheGeneratedTree() {
        when(ollama.generateStructured(anyString(), anyString(), anyMap())).thenReturn("""
                {"units":[
                  {"name":"Unidad 1","topics":[
                    {"name":"Tema 1","concepts":[{"name":"Concepto 1"},{"name":"Concepto 2"}]},
                    {"name":"Tema 2","concepts":[{"name":"Concepto 3"}]}
                  ]},
                  {"name":"Unidad 2","topics":[
                    {"name":"Tema 3","concepts":[{"name":"Concepto 4"}]}
                  ]}
                ]}
                """);

        DocumentExtractionResponse result = service.extract(file);

        assertEquals(2, result.units().size());
        assertEquals(2, result.units().get(0).topics().size());
        assertEquals(2, result.units().get(0).topics().get(0).concepts().size());
        assertEquals("Concepto 4",
                result.units().get(1).topics().get(0).concepts().get(0).name());
        verify(ollama).generateStructured(anyString(), anyString(), anyMap());
    }

    @Test
    void givesClaudeTheOriginalPdfInsteadOfOnlyExtractedText() {
        byte[] pdf = new byte[]{1, 2, 3};
        when(ollama.supportsNativePdfInput()).thenReturn(true);
        when(pdfExtractor.validateAndRead(file, 100)).thenReturn(pdf);
        when(ollama.generateStructuredWithPdf(anyString(), anyString(), eq(pdf), anyMap()))
                .thenReturn("""
                        {"units":[{"name":"Algebra","topics":[{"name":"Ecuaciones","concepts":[{"name":"Igualdad"}]}]}]}
                        """);

        DocumentExtractionResponse result = service.extract(file);

        assertEquals(1, result.units().size());
        verify(ollama).generateStructuredWithPdf(
                contains("Actúa como docente"),
                contains("PDF adjunto completo"),
                eq(pdf),
                eq(DocumentExtractionSchema.schema()));
        verify(ollama, never()).generateStructured(anyString(), anyString(), anyMap());
        verify(extractor, never()).extract(file);
    }

    @Test
    void splitsChunkWhenModelOutputIsTruncated() {
        when(extractor.extract(file)).thenReturn(
                "Unidad Algebra. Tema Ecuaciones. Concepto Igualdad.\n".repeat(25));
        String valid = """
                {"units":[{"name":"Algebra","topics":[{"name":"Ecuaciones","concepts":[{"name":"Igualdad"}]}]}]}
                """;
        when(ollama.generateStructured(anyString(), anyString(), anyMap()))
                .thenThrow(new AiModelClient.ModelOutputTruncatedException(
                        "LlamaCppChat alcanzó el límite de tokens de salida.", "{\"units\":["))
                .thenReturn(valid, valid);

        DocumentExtractionResponse result = service.extract(file);

        assertEquals(1, result.units().size());
        assertEquals(1, result.units().get(0).topics().get(0).concepts().size());
        verify(ollama, times(3)).generateStructured(anyString(), anyString(), anyMap());
        verify(ollama).generateStructured(anyString(), contains("parte 2 de 2"), anyMap());
    }

    // Input: plan con caracterización, actividades y temario.
    // Resultado esperado: al modelo solo le llega el temario.
    @Test
    void sendsOnlyTheTemarioSectionToTheModel() {
        when(extractor.extract(file)).thenReturn("""
                2. Presentación
                Intención didáctica
                El profesor debe fomentar actividades de indagación y búsqueda.
                6. Temario
                No. Temas Subtemas
                1 Evaluación y complementación del protocolo de investigación.
                1.1 Revisión y consolidación del diseño y contenido del protocolo
                1.1.1 Estructura del protocolo
                1.1.2 Las fuentes de consulta
                7. Actividades de aprendizaje de los temas
                Elaborar un análisis FODA para evaluar el protocolo.
                """);
        when(ollama.generateStructured(anyString(), anyString(), anyMap())).thenReturn("""
                {"units":[{"name":"Evaluación y complementación del protocolo","topics":[{"name":"Revisión y consolidación","concepts":[{"name":"Estructura del protocolo"}]}]}]}
                """);

        service.extract(file);

        verify(ollama).generateStructured(
                anyString(), contains("1.1.1 Estructura del protocolo"), anyMap());
        verify(ollama, never()).generateStructured(
                anyString(), contains("Intención didáctica"), anyMap());
        verify(ollama, never()).generateStructured(
                anyString(), contains("FODA"), anyMap());
    }

    // Input: el modelo devuelve secciones administrativas junto al temario real.
    // Resultado esperado: se descartan las administrativas y se conserva lo real.
    @Test
    void dropsAdministrativeSectionsReturnedByTheModel() {
        when(ollama.generateStructured(anyString(), anyString(), anyMap())).thenReturn("""
                {"units":[
                  {"name":"Evaluación y complementación del protocolo","topics":[
                    {"name":"Revisión del protocolo","concepts":[{"name":"Estructura del protocolo"}]}
                  ]},
                  {"name":"Actividades de aprendizaje","topics":[
                    {"name":"Análisis FODA","concepts":[{"name":"Plan de trabajo semestral"}]}
                  ]},
                  {"name":"Intención didáctica","topics":[
                    {"name":"Portafolio","concepts":[{"name":"Evidencias"}]}
                  ]}
                ]}
                """);

        DocumentExtractionResponse result = service.extract(file);

        assertEquals(1, result.units().size());
        assertEquals("Evaluación y complementación del protocolo",
                result.units().get(0).name());
    }

    // Input: PDF que el modelo representa con units vacío.
    // Resultado esperado: devuelve error de ausencia de jerarquía académica utilizable.
    @Test
    void rejectsEmptyHierarchyAsUnrelatedOrUnusableContent() {
        when(ollama.generateStructured(anyString(), anyString(), anyMap()))
                .thenReturn("{\"units\":[]}");

        assertThrows(DocumentExtractionService.NoUsableHierarchyException.class,
                () -> service.extract(file));
    }

    // Input: unidad sin temas.
    // Resultado esperado: rechaza la estructura incompleta.
    @Test
    void rejectsUnitWithoutTopics() {
        when(ollama.generateStructured(anyString(), anyString(), anyMap())).thenReturn(
                "{\"units\":[{\"name\":\"Unidad 1\",\"topics\":[]}]}");

        assertThrows(DocumentExtractionService.IncompleteHierarchyException.class,
                () -> service.extract(file));
    }

    // Input: tema sin conceptos.
    // Resultado esperado: rechaza la estructura incompleta.
    @Test
    void rejectsTopicWithoutConcepts() {
        when(ollama.generateStructured(anyString(), anyString(), anyMap())).thenReturn(
                "{\"units\":[{\"name\":\"Unidad 1\",\"topics\":[{\"name\":\"Tema 1\",\"concepts\":[]}]}]}");

        assertThrows(DocumentExtractionService.IncompleteHierarchyException.class,
                () -> service.extract(file));
    }

    // Input: nombre vacío dentro de un nodo.
    // Resultado esperado: rechaza la salida como inválida.
    @Test
    void rejectsBlankNodeName() {
        when(ollama.generateStructured(anyString(), anyString(), anyMap())).thenReturn(
                "{\"units\":[{\"name\":\" \",\"topics\":[{\"name\":\"Tema\",\"concepts\":[{\"name\":\"Concepto\"}]}]}]}");

        assertThrows(DocumentExtractionService.IncompleteHierarchyException.class,
                () -> service.extract(file));
    }

    // Input: JSON con texto adicional o campo no permitido.
    // Resultado esperado: rechaza en lugar de repararlo.
    @Test
    void rejectsTrailingOrExtraJson() {
        List<String> invalidOutputs = List.of(
                "{\"units\":[]} texto extra",
                "{\"units\":[],\"explanation\":\"extra\"}",
                "{\"units\":[{\"name\":\"Unidad\",\"topics\":[{\"name\":\"Tema\",\"concepts\":[{\"name\":\"Concepto\",\"extra\":true}]}]}]}");

        for (String output : invalidOutputs) {
            when(ollama.generateStructured(anyString(), anyString(), anyMap())).thenReturn(output);
            assertThrows(RuntimeException.class,
                    () -> service.extract(file),
                    output);
        }
    }
}
