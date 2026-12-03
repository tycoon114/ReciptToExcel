package kr.local.receipts;

import java.io.ByteArrayOutputStream;
import java.nio.file.*;
import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import org.apache.pdfbox.pdmodel.*;
import org.apache.pdfbox.pdmodel.font.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;

class ImportFilesTest {
    @TempDir Path data;
    private ImportFiles store() throws Exception { return new ImportFiles(JsonMapper.builder().build(), data.toString()); }
    private byte[] pdf(boolean text) throws Exception { return pdf(text, "Sample account 61000"); }
    private byte[] pdf(boolean text, String label) throws Exception {
        try (var doc = new PDDocument(); var out = new ByteArrayOutputStream()) {
            var page = new PDPage(); doc.addPage(page);
            if (text) try (var stream = new PDPageContentStream(doc, page)) {
                stream.beginText(); stream.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                stream.newLineAtOffset(50, 700); stream.showText(label); stream.endText();
            }
            doc.save(out); return out.toByteArray();
        }
    }
    @Test void documentKindsPersistAndDownloadOriginalBytes() throws Exception {
        var files = store();
        for (var kind : new ImportFiles.Kind[]{ImportFiles.Kind.CARD_PDF, ImportFiles.Kind.ACCOUNT_PDF, ImportFiles.Kind.TAX_INVOICE}) {
            var bytes = pdf(true, "Sample " + kind.name());
            var entry = files.upload(kind, new MockMultipartFile("file", "자료.pdf", "application/pdf", bytes));
            assertEquals(kind, entry.kind()); assertEquals(1, entry.pages());
            assertArrayEquals(bytes, Files.readAllBytes(files.original(entry.id())));
        }
        assertEquals(3, store().list().size());
    }
    @Test void scannedStatementsAndBrokenFilesAreRejectedWithoutEntries() throws Exception {
        var files = store();
        for (var kind : new ImportFiles.Kind[]{ImportFiles.Kind.CARD_PDF, ImportFiles.Kind.ACCOUNT_PDF})
            assertThrows(ResponseStatusException.class, () -> files.upload(kind, new MockMultipartFile("file", "scan.pdf", "application/pdf", pdf(false))));
        assertThrows(ResponseStatusException.class, () -> files.upload(ImportFiles.Kind.CARD_PDF, new MockMultipartFile("file", "bad.pdf", "application/pdf", new byte[]{1,2,3})));
        assertTrue(files.list().isEmpty());
    }
    @Test void imagesAreStoredInTheirOwnCategory() throws Exception {
        var out = new ByteArrayOutputStream(); ImageIO.write(new BufferedImage(30,30,BufferedImage.TYPE_INT_RGB), "png", out);
        var files = store();
        var entry = files.upload(ImportFiles.Kind.RECEIPT_PHOTO, new MockMultipartFile("file", "photo.png", "image/png", out.toByteArray()));
        assertEquals("image/png", entry.mediaType()); assertEquals(0, entry.pages());
        assertEquals(1, store().list().size());
        assertThrows(ResponseStatusException.class, () -> files.upload(ImportFiles.Kind.CARD_PDF, new MockMultipartFile("file", "photo.png", "image/png", out.toByteArray())));
    }
    @Test void renamedIdenticalFilesAreRejectedAcrossKindsAndIdentifyTheExistingUpload() throws Exception {
        var files = store(); byte[] bytes = pdf(true);
        var original = files.upload(ImportFiles.Kind.CARD_PDF, new MockMultipartFile("file", "original.pdf", "application/pdf", bytes));
        assertTrue(original.sha256().matches("[0-9a-f]{64}"));
        var duplicate = assertThrows(ImportFiles.DuplicateFileException.class, () -> files.upload(ImportFiles.Kind.ACCOUNT_PDF,
                new MockMultipartFile("file", "renamed.pdf", "application/pdf", bytes)));
        assertEquals(original.id(), duplicate.existing().id());
        assertTrue(duplicate.getReason().contains("original.pdf"));
        assertTrue(duplicate.getReason().contains("법인카드"));
        assertTrue(duplicate.getReason().contains("등록일:"));
        var response = new ApiErrors().duplicateImport(duplicate);
        assertEquals(409, response.getStatusCode().value());
        assertEquals("DUPLICATE_IMPORT", ((java.util.Map<?,?>)response.getBody()).get("code"));
        assertEquals(1, files.list().size());
        assertArrayEquals(bytes, Files.readAllBytes(files.original(original.id())));
        try (var paths = Files.list(data.resolve("imports"))) { assertEquals(2, paths.count()); }
    }

    @Test void legacyUploadsGetHashesAndDeletionAllowsRegisteringTheSameBytesAgain() throws Exception {
        var files = store(); byte[] bytes = pdf(true);
        var original = files.upload(ImportFiles.Kind.CARD_PDF, new MockMultipartFile("file", "legacy.pdf", "application/pdf", bytes));
        var mapper = JsonMapper.builder().build(); Path metadata = data.resolve("imports").resolve(original.id()+".json");
        var tree = (tools.jackson.databind.node.ObjectNode)mapper.readTree(Files.readString(metadata));
        tree.remove("sha256"); Files.writeString(metadata, mapper.writeValueAsString(tree));
        var reopened = store(); assertNull(reopened.get(original.id()).sha256());
        assertThrows(ImportFiles.DuplicateFileException.class, () -> reopened.upload(ImportFiles.Kind.CARD_PDF,
                new MockMultipartFile("file", "renamed.pdf", "application/pdf", bytes)));
        assertEquals(original.sha256(), reopened.get(original.id()).sha256());
        assertEquals(original.uploadedAt(), reopened.get(original.id()).uploadedAt());
        reopened.delete(original.id());
        var replacement = reopened.upload(ImportFiles.Kind.CARD_PDF, new MockMultipartFile("file", "again.pdf", "application/pdf", bytes));
        assertNotEquals(original.id(), replacement.id()); assertEquals(1, reopened.list().size());
    }

    @Test void differentBytesWithTheSameNameAreAllowed() throws Exception {
        var files = store();
        var first = files.upload(ImportFiles.Kind.CARD_PDF, new MockMultipartFile("file", "same.pdf", "application/pdf", pdf(true,"One transaction")));
        var second = files.upload(ImportFiles.Kind.CARD_PDF, new MockMultipartFile("file", "same.pdf", "application/pdf", pdf(true,"Another transaction")));
        assertNotEquals(first.sha256(), second.sha256()); assertEquals(2, files.list().size());
    }

    @Test void simultaneousIdenticalUploadsOnlyRegisterOnce() throws Exception {
        var files = store(); byte[] bytes = pdf(true); var start = new java.util.concurrent.CountDownLatch(1);
        var pool = java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            java.util.concurrent.Callable<Boolean> upload = () -> {
                start.await();
                try { files.upload(ImportFiles.Kind.CARD_PDF, new MockMultipartFile("file", "race.pdf", "application/pdf", bytes)); return true; }
                catch (ImportFiles.DuplicateFileException e) { return false; }
            };
            var first = pool.submit(upload); var second = pool.submit(upload); start.countDown();
            int saved = (first.get(10, java.util.concurrent.TimeUnit.SECONDS) ? 1 : 0)
                    + (second.get(10, java.util.concurrent.TimeUnit.SECONDS) ? 1 : 0);
            assertEquals(1, saved); assertEquals(1, files.list().size());
        } finally { pool.shutdownNow(); }
    }

    @Test void arbitraryPathsAreRejected() throws Exception {
        assertThrows(ResponseStatusException.class, () -> store().get("../../application.properties"));
    }
}
