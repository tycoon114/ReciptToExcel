package kr.local.receipts;

import java.io.ByteArrayInputStream;
import java.nio.file.Path;
import java.util.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;

class ImportVatDuplicatesTest {
    @TempDir Path data;
    private final tools.jackson.databind.ObjectMapper json=JsonMapper.builder().build();
    private ImportAnalysis.Document doc(boolean card,String number,Long supply,Long vat,String purpose) {
        var row=new ImportAnalysis.Transaction(1,2,"2026-08-03","","샘플공급처",number,card?"사용":"매입",card?"12345678":"SAMPLE-INVOICE","",110000L,supply,vat,null,null,null,"사무용품","KRW","");
        String id=card?"card":"invoice";
        var file=new ImportFiles.Entry(id,card?ImportFiles.Kind.CARD_PDF:ImportFiles.Kind.TAX_INVOICE,id+".pdf",1,"application/pdf",1,card?"2026-08-01T00:00:00Z":"2026-08-02T00:00:00Z",card?"":"매입");
        var tax=new ImportAnalysis.CardReview(1,2,"",number,"TEST",null,new VatDeductionReview.Result("CANDIDATE","공제 후보","샘플","SAMPLE","test"),vat,"now","");
        var result=new ImportAnalysis.Result(id,"READY","now",List.of(row),List.of(),card?List.of(tax):List.of());
        var value=new ImportAnnotations.Value(purpose,"업무용","","now","revision");
        return new ImportAnalysis.Document(file,result,Map.of(row.annotationKey(),value));
    }
    private List<ImportAnalysis.Document> source(){return List.of(doc(true,"000-00-00029",100000L,10000L,"사무용품"),doc(false,"000-00-00029",100000L,10000L,"사무용품"));}
    private ImportVatDuplicates.Review first(List<ImportAnalysis.Document> docs){return docs.get(0).vatDuplicateReviews().values().iterator().next();}
    private long total(List<ImportAnalysis.Document> docs){return docs.stream().flatMap(x->x.vatDuplicateReviews().values().stream()).mapToLong(x->x.effectiveVat()==null?0:x.effectiveVat()).sum();}
    private List<ImportAnalysis.Document> choose(ImportVatDuplicates service,List<ImportAnalysis.Document> docs,List<ImportAnalysis.Document> original,String action) throws Exception {
        var current=first(docs);service.decide(docs,new ImportVatDuplicates.Request(current.groupId(),action,current.version()));return service.apply(original);
    }
    @Test void pendingSameSeparateLaterPersistAndNeverRemoveEitherSourceRow() throws Exception {
        var service=new ImportVatDuplicates(json,data.toString());var original=source();var docs=service.apply(original);
        assertEquals(10000,total(docs));assertEquals(10000L,docs.get(1).vatDuplicateReviews().values().iterator().next().heldVat());
        docs=choose(service,docs,original,"SAME");assertEquals(10000,total(docs));
        assertEquals(10000L,first(docs).excludedVat());assertEquals(0L,first(docs).effectiveVat());
        assertEquals(10000,total(new ImportVatDuplicates(json,data.toString()).apply(original)));
        assertEquals(110000L,docs.get(0).analysis().rows().get(0).amount());assertEquals(110000L,docs.get(1).analysis().rows().get(0).amount());
        try(var book=new XSSFWorkbook(new ByteArrayInputStream(ImportWorkbook.create(docs,"2026-08")))){
            assertEquals(2,book.getSheet("통합내역").getLastRowNum());
            assertEquals(1,book.getSheet("카드내역").getLastRowNum());assertEquals(1,book.getSheet("세금계산서").getLastRowNum());
            assertEquals(2,book.getSheet("중복공제 검토").getLastRowNum());
            for(var row:book.getSheet("부가세 요약"))if("불공제 분류 세액 (원)".equals(row.getCell(0).getStringCellValue()))assertEquals(0,row.getCell(1).getNumericCellValue());
        }
        docs=choose(service,docs,original,"SEPARATE");assertEquals(20000,total(docs));assertNull(first(docs).excludedVat());
        docs=choose(service,docs,original,"LATER");assertEquals(10000,total(docs));assertTrue(first(docs).needsReview());
        assertTrue(service.apply(List.of(original.get(1))).get(0).vatDuplicateReviews().isEmpty());
    }
    @Test void businessNumbersMustMatchWhenBothPresentButNamesCanFallbackWhenMissing() throws Exception {
        var service=new ImportVatDuplicates(json,data.toString());
        var different=List.of(source().get(0),doc(false,"000-00-00015",100000L,10000L,"사무용품"));
        assertTrue(service.apply(different).stream().allMatch(x->x.vatDuplicateReviews().isEmpty()));
        var fallback=List.of(doc(true,"",100000L,10000L,"사무용품"),source().get(1));
        assertEquals("PENDING",first(service.apply(fallback)).status());
    }
    @Test void conflictingTaxOrExcludedPurposeCannotBecomeAnExtraDeduction() throws Exception {
        var service=new ImportVatDuplicates(json,data.toString());
        var mismatch=List.of(source().get(0),doc(false,"000-00-00029",99000L,11000L,"사무용품"));
        var docs=service.apply(mismatch);assertEquals(0,total(docs));
        docs=choose(service,docs,mismatch,"SAME");assertEquals(0,total(docs));assertTrue(first(docs).needsReview());assertNull(first(docs).excludedVat());
        var entertainment=List.of(source().get(0),doc(false,"000-00-00029",100000L,10000L,"거래처 식사·접대"));
        assertEquals(0,total(service.apply(entertainment)));
    }
    @Test void staleDecisionsAreRejectedAndNewRowsDoNotInheritTheOldDecision() throws Exception {
        var service=new ImportVatDuplicates(json,data.toString());var original=source();var before=service.apply(original);var stale=first(before);
        var after=choose(service,before,original,"SAME");
        assertThrows(org.springframework.web.server.ResponseStatusException.class,()->service.decide(after,new ImportVatDuplicates.Request(stale.groupId(),"SEPARATE",stale.version())));
        var changed=List.of(original.get(0),doc(false,"000-00-00029",99000L,11000L,"사무용품"));
        assertEquals("PENDING",first(service.apply(changed)).status());
    }
}
