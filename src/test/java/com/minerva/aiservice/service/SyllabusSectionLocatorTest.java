package com.minerva.aiservice.service;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class SyllabusSectionLocatorTest {

    private static final String TEMARIO = """
            No. Temas Subtemas
            1 Evaluación y complementación del protocolo de investigación.
            1.1 Revisión y consolidación del diseño y contenido del protocolo
            1.1.1 Estructura del protocolo
            1.1.2. Las fuentes de consulta.
            2 Desarrollo de la metodología del proyecto de investigación.
            2.1 Aplicación de los instrumentos y métodos experimentales
            2.2 Desarrollo de la metodología
            3 Presentación del Informe de investigación.
            3.1 Elementos que integran el informe de investigación
            Complementarios o finales:
            Fuentes de Información
            Anexos
            3.2 Presentación oral del producto de investigación
            """;

    // Formato TecNM: secciones numeradas, con encabezado y pie en cada página.
    @Test
    void keepsOnlyTheNumberedTemarioSection() {
        String text = """
                ## Pagina 1

                TECNOLÓGICO NACIONAL DE MÉXICO
                2. Presentación
                Caracterización de la asignatura
                En el tema I. Evaluación y complementación del protocolo de investigación, se busca revisar el documento.
                Intención didáctica
                El profesor debe fomentar actividades de indagación.
                ©TecNM mayo 2016 Página | 1

                ## Pagina 2

                TECNOLÓGICO NACIONAL DE MÉXICO
                4. Competencia(s) a desarrollar
                Consolida el protocolo para ejecutar la investigación.
                6. Temario
                %s
                ©TecNM mayo 2016 Página | 2

                ## Pagina 3

                TECNOLÓGICO NACIONAL DE MÉXICO
                7. Actividades de aprendizaje de los temas
                Elaborar un análisis FODA para evaluar el protocolo.
                11. Fuentes de información
                American Psychological Association (2002). Manual de estilo.
                ©TecNM mayo 2016 Página | 3
                """.formatted(TEMARIO);

        String section = SyllabusSectionLocator.locate(text).orElseThrow();

        assertTrue(section.startsWith("6. Temario"));
        assertTrue(section.contains("1.1.1 Estructura del protocolo"));
        assertTrue(section.contains("Anexos"));
        assertTrue(section.contains("3.2 Presentación oral"));
        for (String ajeno : new String[]{
                "Caracterización", "Intención didáctica", "FODA", "Manual de estilo",
                "TECNOLÓGICO NACIONAL", "Página", "## Pagina", "Competencia(s) a desarrollar"}) {
            assertFalse(section.contains(ajeno), ajeno);
        }
    }

    // Sin numeración, la sección termina en la siguiente sección conocida.
    @Test
    void endsAtTheNextKnownSectionWhenHeadingsAreNotNumbered() {
        String text = """
                Intención didáctica
                El profesor debe fomentar actividades de indagación.
                Contenido temático
                %s
                Actividades de aprendizaje
                Elaborar un análisis FODA para evaluar el protocolo.
                """.formatted(TEMARIO);

        String section = SyllabusSectionLocator.locate(text).orElseThrow();

        assertTrue(section.contains("2.2 Desarrollo de la metodología"));
        assertFalse(section.contains("FODA"));
        assertFalse(section.contains("indagación"));
    }

    // Otros formatos: no se inventa un recorte; la extracción usa todo el texto.
    @Test
    void returnsEmptyWhenThereIsNoRecognizableTemario() {
        assertTrue(SyllabusSectionLocator.locate(
                "Introducción al curso\nObjetivos generales\nUnidad 1 Redes\n").isEmpty());
        assertTrue(SyllabusSectionLocator.locate(null).isEmpty());
    }

    // Un índice que solo nombra el temario no debe imponerse a la sección real.
    @Test
    void ignoresTableOfContentsEntryAndPicksTheRealSection() {
        String text = """
                Índice
                6. Temario
                7. Actividades de aprendizaje
                6. Temario
                %s
                7. Actividades de aprendizaje
                Elaborar un análisis FODA.
                """.formatted(TEMARIO);

        String section = SyllabusSectionLocator.locate(text).orElseThrow();

        assertTrue(section.contains("1.1.1 Estructura del protocolo"));
        assertFalse(section.contains("FODA"));
    }
}
