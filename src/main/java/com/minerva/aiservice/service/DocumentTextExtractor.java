package com.minerva.aiservice.service;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Locale;
import java.util.logging.Level;
import java.util.logging.Logger;

import org.apache.poi.openxml4j.exceptions.NotOfficeXmlFileException;
import org.apache.poi.ooxml.POIXMLException;
import org.apache.poi.xwpf.extractor.XWPFWordExtractor;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.IBodyElement;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.apache.poi.xwpf.usermodel.XWPFTableCell;
import org.apache.poi.xwpf.usermodel.XWPFTableRow;
import org.apache.poi.xslf.usermodel.XMLSlideShow;
import org.apache.poi.xslf.usermodel.XSLFShape;
import org.apache.poi.xslf.usermodel.XSLFTextShape;
import org.apache.poi.xslf.usermodel.XSLFTable;
import org.apache.poi.xslf.usermodel.XSLFTableCell;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import com.minerva.aiservice.config.AiServiceProperties;

import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class DocumentTextExtractor {
    private static final Logger LOGGER =
            Logger.getLogger(DocumentTextExtractor.class.getName());

    private final PdfTextExtractor pdfTextExtractor;
    private final AiServiceProperties properties;

    public String extract(MultipartFile file) {
        return extract(file, true);
    }

    public String extractForRag(MultipartFile file) {
        return extract(file, true);
    }

    private String extract(MultipartFile file, boolean enforceConfiguredLimits) {
        if (file == null || file.isEmpty()) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "El archivo está vacío.");
        }

        String filename = file.getOriginalFilename();
        if (filename == null) {
            throw unsupportedFormat();
        }

        String normalizedName = filename.toLowerCase(Locale.ROOT);
        byte[] content;
        try {
            content = file.getBytes();
        } catch (IOException exception) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "No se pudo leer el documento.",
                    exception);
        }

        if (enforceConfiguredLimits
                && content.length > properties.limits().maxPdfBytes()) {
            throw new ResponseStatusException(
                    HttpStatusCode.valueOf(413),
                    "El documento excede el límite de tamaño configurado.");
        }

        String text;
        if (normalizedName.endsWith(".pdf")) {
            if (!hasPdfSignature(content)) {
                throw new DocumentTypeMismatchException(
                        "La extensión .pdf no coincide con el contenido del archivo.");
            }
            text = pdfTextExtractor.extract(content);
        } else if (normalizedName.endsWith(".docx")) {
            requireOfficeDocument(content, "wordprocessingml");
            text = extractDocx(content);
        } else if (normalizedName.endsWith(".pptx")) {
            requireOfficeDocument(content, "presentationml");
            text = extractPptx(content);
        } else if (normalizedName.endsWith(".xlsx")) {
            requireOfficeDocument(content, "spreadsheetml");
            text = extractXlsx(content);
        } else if (isTextExtension(normalizedName)) {
            requireTextContent(content);
            text = decodeUtf8(content);
        } else {
            throw unsupportedFormat();
        }

        text = text.strip();
        if (text.isBlank()) {
            throw new NoExtractableTextException(
                    "El documento no contiene texto extraíble.");
        }
        LOGGER.log(Level.INFO,
                "EXTRACCION_DOCUMENTO: formato={0}, caracteresExtraidos={1}",
                new Object[]{extension(normalizedName), text.length()});
        return text;
    }

    private String extractDocx(byte[] content) {
        try (XWPFDocument document = new XWPFDocument(
                new java.io.ByteArrayInputStream(content))) {
            StringBuilder markdown = new StringBuilder();
            for (IBodyElement element : document.getBodyElements()) {
                if (element instanceof XWPFParagraph paragraph) {
                    String value = paragraph.getText().strip();
                    if (value.isEmpty()) continue;
                    String style = paragraph.getStyle();
                    String heading = headingPrefix(style);
                    if (!markdown.isEmpty()) markdown.append('\n');
                    markdown.append(heading).append(value);
                } else if (element instanceof XWPFTable table) {
                    appendWordTable(markdown, table);
                }
            }
            return markdown.toString();
        } catch (IOException | POIXMLException | NotOfficeXmlFileException exception) {
            throw new InvalidDocumentException(
                    "El DOCX no se pudo leer; verifica que no esté dañado o protegido.",
                    exception);
        }
    }

    private String extractPptx(byte[] content) {
        try (XMLSlideShow presentation = new XMLSlideShow(
                new java.io.ByteArrayInputStream(content))) {
            StringBuilder text = new StringBuilder();
            int slideNumber = 0;
            for (var slide : presentation.getSlides()) {
                slideNumber++;
                text.append("## Diapositiva ").append(slideNumber).append('\n');
                for (XSLFShape shape : slide.getShapes()) {
                    if (shape instanceof XSLFTextShape textShape) {
                        text.append(textShape.getText()).append('\n');
                        } else if (shape instanceof XSLFTable table) {
                            appendPowerPointTable(text, table);
                    }
                }
                text.append('\n');
            }
            return text.toString();
        } catch (IOException | POIXMLException | NotOfficeXmlFileException exception) {
            throw new InvalidDocumentException(
                    "El PPTX no se pudo leer; verifica que no esté dañado o protegido.",
                    exception);
        }
    }

    private String extractXlsx(byte[] content) {
        try (XSSFWorkbook workbook = new XSSFWorkbook(
                new java.io.ByteArrayInputStream(content))) {
            StringBuilder text = new StringBuilder();
            for (var sheet : workbook) {
                text.append("## Hoja: ").append(sheet.getSheetName()).append('\n');
                for (var row : sheet) {
                    for (var cell : row) {
                        text.append(cell.toString()).append('\t');
                    }
                    text.append('\n');
                }
                text.append('\n');
            }
            return text.toString();
        } catch (IOException | POIXMLException | NotOfficeXmlFileException exception) {
            throw new InvalidDocumentException(
                    "El XLSX no se pudo leer; verifica que no esté dañado o protegido.",
                    exception);
        }
    }

    private static String headingPrefix(String style) {
        if (style == null) return "";
        return switch (style) {
            case "1", "Heading1", "Título1" -> "# ";
            case "2", "Heading2", "Título2" -> "## ";
            case "3", "Heading3", "Título3" -> "### ";
            default -> "";
        };
    }

    private static void appendWordTable(
            StringBuilder markdown,
            XWPFTable table) {
        if (table.getRows().isEmpty()) return;
        if (!markdown.isEmpty()) markdown.append("\n\n");
        markdown.append("| ");
        XWPFTableRow header = table.getRows().getFirst();
        for (XWPFTableCell cell : header.getTableCells()) {
            markdown.append(cell.getText().replace('|', '/').strip()).append(" | ");
        }
        markdown.append('\n').append('|');
        for (int index = 0; index < header.getTableCells().size(); index++) {
            markdown.append(" --- |");
        }
        markdown.append('\n');
        for (int rowIndex = 1; rowIndex < table.getRows().size(); rowIndex++) {
            markdown.append("| ");
            for (XWPFTableCell cell : table.getRows().get(rowIndex).getTableCells()) {
                markdown.append(cell.getText().replace('|', '/').strip()).append(" | ");
            }
            markdown.append('\n');
        }
    }

    private static void appendPowerPointTable(
            StringBuilder markdown,
            XSLFTable table) {
        if (table.getNumberOfRows() == 0) return;
        if (!markdown.isEmpty()) markdown.append("\n\n");
        markdown.append("| ");
        int columns = table.getNumberOfColumns();
        for (int column = 0; column < columns; column++) {
            XSLFTableCell cell = table.getCell(0, column);
            markdown.append(cell == null ? "" : cell.getText().replace('|', '/').strip())
                    .append(" | ");
        }
        markdown.append('\n').append('|');
        for (int column = 0; column < columns; column++) {
            markdown.append(" --- |");
        }
        markdown.append('\n');
        for (int row = 1; row < table.getNumberOfRows(); row++) {
            markdown.append("| ");
            for (int column = 0; column < columns; column++) {
                XSLFTableCell cell = table.getCell(row, column);
                markdown.append(cell == null ? "" : cell.getText().replace('|', '/').strip())
                        .append(" | ");
            }
            markdown.append('\n');
        }
    }

    private static void requireOfficeDocument(byte[] content, String officeMarker) {
        if (content.length < 4
                || content[0] != 0x50
                || content[1] != 0x4b) {
            throw new DocumentTypeMismatchException(
                    "La extensión no coincide con el contenido Office Open XML.");
        }
        try (var zip = new java.util.zip.ZipInputStream(
                new java.io.ByteArrayInputStream(content))) {
            java.util.zip.ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                if ("[Content_Types].xml".equals(entry.getName())) {
                    String types = new String(
                            zip.readAllBytes(),
                            StandardCharsets.UTF_8);
                    if (!types.contains(officeMarker)) {
                        throw new DocumentTypeMismatchException(
                                "El archivo Office no corresponde al tipo indicado.");
                    }
                    return;
                }
            }
        } catch (IOException exception) {
            throw new InvalidDocumentException(
                    "No se pudo validar el contenido del documento Office.",
                    exception);
        }
        throw new DocumentTypeMismatchException(
                "El archivo no contiene metadatos Office Open XML válidos.");
    }

    private static boolean hasPdfSignature(byte[] content) {
        return content.length >= 5
                && Arrays.equals(
                        content, 0, 5,
                        "%PDF-".getBytes(StandardCharsets.US_ASCII), 0, 5);
    }

    private static boolean isTextExtension(String filename) {
        return filename.endsWith(".txt")
                || filename.endsWith(".md")
                || filename.endsWith(".json")
                || filename.endsWith(".csv")
                || filename.endsWith(".log");
    }

    private static void requireTextContent(byte[] content) {
        for (byte value : content) {
            if (value == 0) {
                throw new DocumentTypeMismatchException(
                        "El archivo declarado como texto contiene datos binarios.");
            }
        }
    }

    private static String decodeUtf8(byte[] content) {
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(content))
                    .toString();
        } catch (CharacterCodingException exception) {
            throw new DocumentTypeMismatchException(
                    "El archivo declarado como texto no es UTF-8 válido.",
                    exception);
        }
    }

    private static String extension(String filename) {
        int index = filename.lastIndexOf('.');
        return index >= 0 ? filename.substring(index) : "desconocido";
    }

    private static ResponseStatusException unsupportedFormat() {
        return new ResponseStatusException(
                HttpStatus.UNSUPPORTED_MEDIA_TYPE,
                "Solo se aceptan PDF, DOCX, PPTX, XLSX, TXT, MD, JSON, CSV o LOG.");
    }

    public static class InvalidDocumentException extends RuntimeException {
        public InvalidDocumentException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    public static class NoExtractableTextException extends RuntimeException {
        public NoExtractableTextException(String message) {
            super(message);
        }
    }

    public static class DocumentTextTooLargeException extends RuntimeException {
        public DocumentTextTooLargeException(String message) {
            super(message);
        }
    }

    public static class DocumentTypeMismatchException extends RuntimeException {
        public DocumentTypeMismatchException(String message) {
            super(message);
        }

        public DocumentTypeMismatchException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
