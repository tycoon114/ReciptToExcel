package kr.local.receipts;

import java.io.ByteArrayInputStream;
import java.nio.file.*;
import java.util.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;

class ImportAnnotationConfirmationTest {
    @TempDir Path data;
    private final tools.jackson.databind.ObjectMapper json=JsonMapper.builder().build();
    private ImportAnalysis setup() throws Exception {
        var files=new ImportFiles(json,data.toString());var analysis=new ImportAnalysis(files,json,data.toString());
        var lookup=new NtsBusinessLookup(null,json,""){
            @Override Map<String,Result> requestBatch(List<String> numbers){fail("Confirmation must not query NTS");return Map.of();}
        };
        new ImportCardVat(analysis,lookup,json,java.time.Clock.systemUTC()).generateTestMonth("2026-11");
        return analysis;
    }
    private ImportAnalysis.Document card(ImportAnalysis analysis) throws Exception {
        return analysis.list().stream().filter(doc->doc.file().kind()==ImportFiles.Kind.CARD_PDF).findFirst().orElseThrow();
    }
    private ImportAnnotations.Value value(ImportAnalysis.Document doc){return doc.annotations().get(doc.analysis().rows().get(0).annotationKey());}
    private ImportAnnotations.Edit edit(ImportAnalysis.Document doc,String purpose,String relation,String memo,String action){
        var row=doc.analysis().rows().get(0);var before=value(doc);
        return new ImportAnnotations.Edit(doc.file().id(),row.annotationKey(),before==null?"":before.revision(),purpose,relation,memo,null,action);
    }
    private void save(ImportAnalysis analysis,ImportAnnotations.Edit... edits) throws Exception {
        analysis.saveAnnotations(new ImportAnnotations.Request("2026-11",List.of(edits)));
    }
    @Test void confirmationPersistsAndAnyContentEditRequiresReconfirmation() throws Exception {
        var analysis=setup();var original=card(analysis);
        byte[] source=Files.readAllBytes(data.resolve("import-generated-tests/2026-11.json"));
        save(analysis,edit(original,"직원 식사","업무용","점심","KEEP"));
        var entered=card(analysis);assertEquals("ENTERED",value(entered).inputStatus());
        save(analysis,edit(entered,"직원 식사","업무용","점심","CONFIRM"));
        var confirmed=card(analysis);assertEquals("CONFIRMED",value(confirmed).inputStatus());assertFalse(value(confirmed).confirmedAt().isBlank());
        java.time.Instant.parse(value(confirmed).confirmedAt());
        assertEquals(entered.analysis().cardReviews(),confirmed.analysis().cardReviews());
        var reloaded=new ImportAnalysis(new ImportFiles(json,data.toString()),json,data.toString());
        assertEquals(value(confirmed),value(card(reloaded)));
        var stale=edit(entered,"직원 식사","업무용","점심","UNCONFIRM");
        assertEquals(409,assertThrows(ResponseStatusException.class,()->save(analysis,stale)).getStatusCode().value());
        save(analysis,edit(confirmed,"직원 식사","업무용","점심","KEEP"));
        assertEquals(value(confirmed).confirmedAt(),value(card(analysis)).confirmedAt());
        for(String field:List.of("purpose","businessRelation","memo","description")){
            var before=card(analysis);var row=before.analysis().rows().get(0);
            var update=new ImportAnnotations.Edit(before.file().id(),row.annotationKey(),value(before).revision(),
                field.equals("purpose")?"사무용품":"직원 식사",field.equals("businessRelation")?"혼합":"업무용",
                field.equals("memo")?"수정":"점심",field.equals("description")?"적요 수정":null,"KEEP");
            save(analysis,update);assertEquals("ENTERED",value(card(analysis)).inputStatus(),field);
            assertEquals("",value(card(analysis)).confirmedAt());
            save(analysis,edit(card(analysis),"직원 식사","업무용","점심","CONFIRM"));
        }
        save(analysis,edit(card(analysis),"직원 식사","업무용","점심","UNCONFIRM"));
        assertEquals("ENTERED",value(card(analysis)).inputStatus());
        assertEquals(original.analysis().rows(),card(analysis).analysis().rows());
        assertArrayEquals(source,Files.readAllBytes(data.resolve("import-generated-tests/2026-11.json")));
    }
    @Test void incompleteConfirmationRejectsWholeBatchAndLegacyValuesRemainUnconfirmed() throws Exception {
        var legacy=json.readValue("{\"purpose\":\"직원 식사\",\"businessRelation\":\"업무용\",\"memo\":\"\",\"updatedAt\":\"old\",\"revision\":\"r\"}",ImportAnnotations.Value.class);
        assertEquals("ENTERED",legacy.inputStatus());assertEquals("",legacy.confirmedAt());
        assertEquals("EMPTY",ImportAnnotations.status(null));
        var analysis=setup();var doc=card(analysis);var row=doc.analysis().rows().get(1);
        var incomplete=new ImportAnnotations.Edit(doc.file().id(),row.annotationKey(),"","직원 식사","미확인","",null,"CONFIRM");
        assertThrows(ResponseStatusException.class,()->save(analysis,edit(doc,"직원 식사","업무용","","CONFIRM"),incomplete));
        assertTrue(card(analysis).annotations().isEmpty());
        assertThrows(ResponseStatusException.class,()->save(analysis,edit(doc,"","업무용","","CONFIRM")));
    }
    @Test void exportCarriesStatusAndTimestampOnAllTransactionSheets() throws Exception {
        var analysis=setup();save(analysis,edit(card(analysis),"직원 식사","업무용","점심","CONFIRM"));
        var expected=value(card(analysis)).confirmedAt();
        try(var book=new XSSFWorkbook(new ByteArrayInputStream(ImportWorkbook.create(analysis.list(),"2026-11")))){
            for(String name:List.of("통합내역","카드내역","계좌입출금","세금계산서","카드 부가세 검토")){
                var sheet=book.getSheet(name);assertNotNull(sheet,name);
                int state=column(sheet,"사용 목적 입력 상태"),at=column(sheet,"사용자 확인일시");
                assertTrue(state>=0);assertTrue(at>=0);
                if(name.equals("카드내역")){
                    assertEquals("사용자 확인 완료",sheet.getRow(1).getCell(state).getStringCellValue());
                    assertEquals(expected,sheet.getRow(1).getCell(at).getStringCellValue());
                    assertEquals(61000d,sheet.getRow(1).getCell(7).getNumericCellValue());
                    assertEquals("미입력",sheet.getRow(2).getCell(state).getStringCellValue());
                    assertEquals("",sheet.getRow(2).getCell(at).getStringCellValue());
                }
            }
            boolean found=false;
            for(var sheet:book)for(var row:sheet)if(row.getCell(0)!=null&&"사용 목적 사용자 확인 완료 (건)".equals(row.getCell(0).toString())){
                assertEquals(1d,row.getCell(1).getNumericCellValue());found=true;
            }
            assertTrue(found);
        }
    }
    private int column(org.apache.poi.ss.usermodel.Sheet sheet,String name){
        for(var cell:sheet.getRow(0))if(name.equals(cell.toString()))return cell.getColumnIndex();
        throw new AssertionError(name);
    }
}
