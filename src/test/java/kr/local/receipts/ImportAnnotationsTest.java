package kr.local.receipts;

import java.io.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;

class ImportAnnotationsTest {
    @TempDir Path data;
    private final tools.jackson.databind.ObjectMapper json = JsonMapper.builder().build();
    private ImportAnalysis.Document card(List<ImportAnalysis.Document> documents) {
        return documents.stream().filter(document -> document.file().kind() == ImportFiles.Kind.CARD_PDF).findFirst().orElseThrow();
    }
    private ImportAnnotations.Request request(ImportAnalysis.Document document, String revision, String purpose, String relation, String memo) {
        var row = document.analysis().rows().get(0);
        return new ImportAnnotations.Request(row.date().substring(0,7), List.of(new ImportAnnotations.Edit(
                document.file().id(), row.annotationKey(), revision, purpose, relation, memo)));
    }
    @Test void supplementsPersistAndReevaluateWithoutChangingSourcesOrCallingNts() throws Exception {
        var files = new ImportFiles(json, data.toString()); var analysis = new ImportAnalysis(files,json,data.toString());
        var nts = new NtsBusinessLookup(null,json,"") {
            @Override Map<String, Result> requestBatch(List<String> numbers) { fail("Saving annotations must not call NTS"); return Map.of(); }
        };
        var service = new ImportCardVat(analysis,nts,json,Clock.fixed(Instant.parse("2026-11-30T00:00:00Z"),ZoneOffset.UTC));
        var before = card(service.generateTestMonth("2026-11"));
        byte[] source = Files.readAllBytes(data.resolve("import-generated-tests/2026-11.json"));
        var after = card(analysis.saveAnnotations(request(before,"","거래처 식사·접대","업무용","거래처 회의 후 식사")));
        assertEquals(before.analysis().rows(),after.analysis().rows());
        assertEquals("NON_DEDUCTIBLE",after.analysis().cardReviews().get(0).review().code());
        assertNull(after.analysis().cardReviews().get(0).candidateVat());
        assertEquals(before.analysis().cardReviews().get(0).lookup(),after.analysis().cardReviews().get(0).lookup());
        assertArrayEquals(source,Files.readAllBytes(data.resolve("import-generated-tests/2026-11.json")));
        var row = after.analysis().rows().get(0);var value=after.annotations().get(row.annotationKey());
        assertEquals(value,card(new ImportAnalysis(files,json,data.toString()).list()).annotations().get(row.annotationKey()));
        var conflict=assertThrows(ResponseStatusException.class,()->analysis.saveAnnotations(request(before,"","직원 식사","업무용","")));
        assertEquals(409,conflict.getStatusCode().value());
        after=card(analysis.saveAnnotations(request(after,value.revision(),"직원 식사","업무용","직원 점심")));
        assertEquals(5545L,after.analysis().cardReviews().get(0).candidateVat());
        try(var book=new XSSFWorkbook(new ByteArrayInputStream(ImportWorkbook.create(analysis.list(),"2026-11")))) {
            var sheet=book.getSheet("카드내역");int purpose=-1;
            for(var cell:sheet.getRow(0))if(cell.toString().equals("사용 목적"))purpose=cell.getColumnIndex();
            assertTrue(purpose>=0);assertEquals("직원 식사",sheet.getRow(1).getCell(purpose).getStringCellValue());
            assertEquals(61000d,sheet.getRow(1).getCell(7).getNumericCellValue());
            assertEquals(5545d,sheet.getRow(1).getCell(21).getNumericCellValue());
        }
        assertEquals(2,json.readTree(Files.readString(data.resolve("import-annotations/state.json"))).path("history").size());
        service.clearTestReviews();assertTrue(analysis.list().isEmpty());
        assertTrue(json.readTree(Files.readString(data.resolve("import-annotations/state.json"))).path("values").isEmpty());
    }
    @Test void reanalysisKeepsMatchingInputsAndRejectsChangedRowsAndInvalidChoices() throws Exception {
        var files = new ImportFiles(json,data.toString());var analysis=new ImportAnalysis(files,json,data.toString());
        byte[] original;
        try(var input=getClass().getResourceAsStream("/import-statements/01_card_transactions.pdf")){assertNotNull(input);original=input.readAllBytes();}
        var entry=files.upload(ImportFiles.Kind.CARD_PDF,new MockMultipartFile("file","card.pdf","application/pdf",original));
        analysis.analyze(entry.id());var before=card(analysis.list());
        var updated=card(analysis.saveAnnotations(request(before,"","직원 식사","혼합","확인 중")));
        assertNull(updated.analysis().cardReviews().get(0).candidateVat());
        analysis.analyze(entry.id());assertEquals(updated.annotations(),card(analysis.list()).annotations());
        assertArrayEquals(original,Files.readAllBytes(files.original(entry.id())));
        var value=updated.annotations().get(updated.analysis().rows().get(0).annotationKey());
        assertThrows(ResponseStatusException.class,()->analysis.saveAnnotations(request(updated,value.revision(),"임의 분류","업무용","")));
        var invalid=new ImportAnnotations.Request("2026-11",List.of(new ImportAnnotations.Edit(entry.id(),"changed-row","","직원 식사","업무용","")));
        assertEquals(409,assertThrows(ResponseStatusException.class,()->analysis.saveAnnotations(invalid)).getStatusCode().value());
        analysis.delete(entry.id());assertTrue(analysis.list().isEmpty());
    }
}
