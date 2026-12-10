package com.minerva.aiservice.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.io.ByteArrayOutputStream;
import java.time.Duration;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.encryption.AccessPermission;
import org.apache.pdfbox.pdmodel.encryption.StandardProtectionPolicy;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import com.minerva.aiservice.config.AiServiceProperties;

class PdfTextExtractorTest {

    private final PdfTextExtractor extractor = new PdfTextExtractor(new AiServiceProperties(
            new AiServiceProperties.Ollama("http://localhost", "qwen3:8b", Duration.ofSeconds(180)),
            new AiServiceProperties.Security("a".repeat(32)),
            new AiServiceProperties.Limits(10485760, 30000)));

    @Test
    void extractsSelectableTextFromUploadedPdf() throws Exception {
        try (PDDocument pdf = new PDDocument(); var bytes = new ByteArrayOutputStream()) {
            PDPage page = new PDPage();
            pdf.addPage(page);
            try (var content = new PDPageContentStream(pdf, page)) {
                content.beginText();
                content.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                content.newLineAtOffset(20, 700);
                content.showText("Unidad Algebra");
                content.endText();
            }
            pdf.save(bytes);
            String text = extractor.extract(new MockMultipartFile(
                    "file", "plan.pdf", "application/pdf", bytes.toByteArray()));
            assertTrue(text.contains("## Pagina"));
            assertTrue(text.contains("Unidad Algebra"));
        }
    }

    @Test
    void validatesNativePdfWithoutRequiringSelectableText() throws Exception {
        try (PDDocument pdf = new PDDocument(); var bytes = new ByteArrayOutputStream()) {
            pdf.addPage(new PDPage());
            pdf.save(bytes);
            byte[] content = bytes.toByteArray();

            assertArrayEquals(content, extractor.validateAndRead(
                    new MockMultipartFile("file", "scanned-plan.pdf",
                            "application/pdf", content),
                    100));
        }
    }

    @Test
    void enforcesClaudeNativePdfPageLimit() throws Exception {
        try (PDDocument pdf = new PDDocument(); var bytes = new ByteArrayOutputStream()) {
            for (int page = 0; page < 101; page++) {
                pdf.addPage(new PDPage());
            }
            pdf.save(bytes);

            assertThrows(PdfTextExtractor.PdfPageLimitException.class,
                    () -> extractor.validateAndRead(new MockMultipartFile(
                            "file", "plan.pdf", "application/pdf", bytes.toByteArray()), 100));
        }
    }

    // Input: PDF válido sin texto seleccionable.
    // Resultado esperado: NoExtractableTextException con mensaje de OCR no soportado.
    @Test
    void rejectsPdfWithoutSelectableText() throws Exception {
        try (PDDocument pdf = new PDDocument(); var bytes = new ByteArrayOutputStream()) {
            pdf.addPage(new PDPage());
            pdf.save(bytes);

            var error = assertThrows(PdfTextExtractor.NoExtractableTextException.class,
                    () -> extractor.extract(new MockMultipartFile(
                            "file", "sin-texto.pdf", "application/pdf", bytes.toByteArray())));

            assertTrue(error.getMessage().contains("OCR"));
        }
    }

    private static byte[] encryptedPdf(String userPassword) throws Exception {
        try (PDDocument pdf = new PDDocument(); var bytes = new ByteArrayOutputStream()) {
            PDPage page = new PDPage();
            pdf.addPage(page);
            try (var content = new PDPageContentStream(pdf, page)) {
                content.beginText();
                content.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                content.newLineAtOffset(20, 700);
                content.showText("Unidad Calculo Integral");
                content.endText();
            }
            AccessPermission permissions = new AccessPermission();
            permissions.setCanExtractContent(false);
            permissions.setCanPrint(false);
            StandardProtectionPolicy policy =
                    new StandardProtectionPolicy("propietario", userPassword, permissions);
            policy.setEncryptionKeyLength(128);
            pdf.protect(policy);
            pdf.save(bytes);
            return bytes.toByteArray();
        }
    }

    // Input: PDF cifrado solo con restricciones (abre sin contraseña).
    // Resultado esperado: se extrae el texto y validateAndRead devuelve una copia sin cifrado.
    @Test
    void acceptsOwnerRestrictedPdfThatOpensWithoutPassword() throws Exception {
        byte[] content = encryptedPdf("");

        String text = extractor.extract(new MockMultipartFile(
                "file", "programa.pdf", "application/pdf", content));
        assertTrue(text.contains("Unidad Calculo Integral"));

        byte[] decrypted = extractor.validateAndRead(new MockMultipartFile(
                "file", "programa.pdf", "application/pdf", content), 100);
        try (PDDocument reopened = Loader.loadPDF(decrypted)) {
            assertFalse(reopened.isEncrypted());
        }
    }

    // Input: PDF que pide contraseña para abrirse.
    // Resultado esperado: InvalidPdfException con mensaje claro.
    @Test
    void rejectsPasswordProtectedPdf() throws Exception {
        byte[] content = encryptedPdf("secreta");

        var error = assertThrows(PdfTextExtractor.InvalidPdfException.class,
                () -> extractor.extract(new MockMultipartFile(
                        "file", "protegido.pdf", "application/pdf", content)));
        assertTrue(error.getMessage().contains("Password-protected"));
        assertThrows(PdfTextExtractor.InvalidPdfException.class,
                () -> extractor.validateAndRead(new MockMultipartFile(
                        "file", "protegido.pdf", "application/pdf", content), 100));
    }

    @Test
    void enforcesTenMiBBoundaryWithoutReadingOversizedUpload() throws Exception {
        MultipartFile file = mock(MultipartFile.class);
        when(file.getOriginalFilename()).thenReturn("plan.pdf");
        when(file.getSize()).thenReturn(10485760L);
        when(file.getBytes()).thenReturn(new byte[]{1});
        assertThrows(PdfTextExtractor.InvalidPdfException.class, () -> extractor.extract(file));
        clearInvocations(file);
        when(file.getSize()).thenReturn(10485761L);
        var error = assertThrows(ResponseStatusException.class, () -> extractor.extract(file));
        assertEquals(413, error.getStatusCode().value());
        verify(file, never()).getBytes();
    }
}
