package kr.local.receipts;

import java.io.ByteArrayInputStream;
import java.nio.file.Path;
import java.util.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;

class ImportCardCancellationsTest {
    @TempDir Path data;
    private final tools.jackson.databind.ObjectMapper json=JsonMapper.builder().build();
    private ImportAnalysis.Transaction row(int line,String date,long amount,Long supply,Long vat,String ref,String original,String type) {
        return new ImportAnalysis.Transaction(1,line,date,"12:00:00","가상거래처","000-00-00015",type,ref,original,
                amount,supply,vat,null,null,null,"직원 점심 식사","KRW","","카드");
    }
    private ImportAnalysis.Transaction original(){return row(2,"2026-08-10",110000,100000L,10000L,"08000001","","사용");}
    private ImportAnalysis.Transaction cancel(){return row(3,"2026-08-11",-110000,-100000L,-10000L,"08010001","08000001","취소");}
    private ImportAnalysis.Document doc(String id,List<ImportAnalysis.Transaction> rows,boolean deductible) {
        var file=new ImportFiles.Entry(id,ImportFiles.Kind.CARD_PDF,id+".xlsx",0,"application/x-receipt-generated-test",0,"2026-12-04T00:00:00Z","");
        var taxes=rows.stream().map(row->{
            String code=row.amount()>0?(deductible?"CANDIDATE":"NON_DEDUCTIBLE"):"REVIEW";
            return new ImportAnalysis.CardReview(row.page(),row.line(),row.sheet(),row.businessNumber(),"TEST",null,
                    new VatDeductionReview.Result(code,code,"가상 검토","TEST","test"),"CANDIDATE".equals(code)?row.vat():null,"","");
        }).toList();
        return new ImportAnalysis.Document(file,new ImportAnalysis.Result(id,"READY","2026-12-04T00:00:00Z",rows,List.of(),taxes));
    }
    private ImportCardCancellations.Review review(ImportAnalysis.Document doc,int index){return ImportCardCancellations.review(doc,doc.analysis().rows().get(index));}
    private ImportCardCancellations.Request request(ImportAnalysis.Document doc,String action){
        var cancellation=doc.analysis().rows().get(1);var state=review(doc,1);
        return new ImportCardCancellations.Request(ImportCardCancellations.member(doc,cancellation),state.candidates().get(0),action,state.version());
    }
    private double summary(org.apache.poi.ss.usermodel.Workbook book,String name){
        for(var row:book.getSheet("부가세 요약"))if(row.getCell(0).getStringCellValue().equals(name))return row.getCell(1).getNumericCellValue();
        throw new AssertionError(name);
    }
    @Test void fullCancellationKeepsBothRowsAndOffsetsCandidateExactlyOnceInExport() throws Exception {
        var service=new ImportCardCancellations(json,data.toString());var source=doc("card",List.of(original(),cancel()),true);
        var docs=service.apply(List.of(source));var result=docs.get(0);
        assertSame(source.analysis(),result.analysis());assertEquals(2,result.analysis().rows().size());
        assertEquals(0L,result.analysis().rows().stream().mapToLong(ImportAnalysis.Transaction::amount).sum());
        assertEquals("FULL_LINKED",review(result,1).status());assertEquals(-10000L,review(result,1).adjustmentVat());
        assertEquals(10000L,review(result,0).effectiveVat());assertFalse(review(result,1).needsReview());
        try(var book=new XSSFWorkbook(new ByteArrayInputStream(ImportWorkbook.create(docs,"2026-08")))) {
            assertEquals(2,book.getSheet("통합내역").getLastRowNum());assertEquals(2,book.getSheet("카드내역").getLastRowNum());
            assertEquals(1,book.getSheet("취소환불 검토").getLastRowNum());
            assertEquals(10000d,book.getSheet("통합내역").getRow(1).getCell(24).getNumericCellValue());
            assertEquals(-10000d,book.getSheet("통합내역").getRow(2).getCell(24).getNumericCellValue());
            assertEquals(10000d,summary(book,"취소 조정 전 공제 후보 (원)"));
            assertEquals(-10000d,summary(book,"전액 취소 조정 세액 (원)"));assertEquals(0d,summary(book,"공제 후보 세액 (원)"));
        }
    }
    @Test void nonDeductibleOriginalNeverCreatesNegativeDeductionAndMissingVatIsNotWrittenIntoSource() throws Exception {
        var service=new ImportCardCancellations(json,data.toString());
        var noVat=row(3,"2026-08-11",-110000,null,null,"C","08000001","환불");
        var result=service.apply(List.of(doc("card",List.of(original(),noVat),false))).get(0);
        assertEquals(0L,review(result,1).effectiveVat());assertNull(result.analysis().rows().get(1).vat());
        result=service.apply(List.of(doc("card",List.of(original(),noVat),true))).get(0);
        assertEquals(-10000L,review(result,1).effectiveVat());assertNull(result.analysis().rows().get(1).vat());
    }
    @Test void unqueriedOriginalRemainsUnknownUntilItsVatReviewIsAvailable() throws Exception {
        var service=new ImportCardCancellations(json,data.toString());var source=doc("card",List.of(original(),cancel()),true);
        var raw=new ImportAnalysis.Document(source.file(),new ImportAnalysis.Result("card","READY","",source.analysis().rows(),List.of()));
        var result=service.apply(List.of(raw)).get(0);
        assertEquals("FULL_VAT_REVIEW",review(result,1).status());assertNull(review(result,0).heldVat());
        assertNull(review(result,0).effectiveVat());assertNull(review(result,1).adjustmentVat());
        result=service.apply(List.of(source)).get(0);assertEquals(-10000L,review(result,1).adjustmentVat());
    }
    @Test void partialUnmatchedAndConflictingVatRemainReviewAndHoldRelatedPositiveCandidate() throws Exception {
        var service=new ImportCardCancellations(json,data.toString());
        var partial=row(3,"2026-08-11",-22000,-20000L,-2000L,"C","08000001","부분취소");
        var result=service.apply(List.of(doc("card",List.of(original(),partial),true))).get(0);
        assertEquals("PARTIAL",review(result,1).status());assertNull(review(result,1).adjustmentVat());
        assertEquals(10000L,review(result,0).heldVat());assertNull(review(result,0).effectiveVat());
        var unmatched=row(3,"2026-08-11",-110000,-100000L,-10000L,"C","OTHER","취소");
        result=service.apply(List.of(doc("card",List.of(original(),unmatched),true))).get(0);
        assertEquals("UNMATCHED",review(result,1).status());assertNull(review(result,0));
        var mismatch=row(3,"2026-08-11",-110000,-99000L,-11000L,"C","08000001","취소");
        result=service.apply(List.of(doc("card",List.of(original(),mismatch),true))).get(0);
        assertEquals("FULL_VAT_REVIEW",review(result,1).status());assertNull(review(result,1).adjustmentVat());
        assertEquals(10000L,review(result,0).heldVat());
    }
    @Test void missingReferenceRequiresConfirmationWhichPersistsAndCanBeRemoved() throws Exception {
        var service=new ImportCardCancellations(json,data.toString());
        var withoutReference=row(3,"2026-08-11",-110000,-100000L,-10000L,"C","","취소");
        var source=List.of(doc("card",List.of(original(),withoutReference),true));var docs=service.apply(source);
        assertEquals("NEEDS_LINK",review(docs.get(0),1).status());
        var stale=request(docs.get(0),"LINK");service.decide(docs,stale);
        docs=new ImportCardCancellations(json,data.toString()).apply(source);
        assertEquals("FULL_LINKED",review(docs.get(0),1).status());var current=docs;
        assertEquals(409,assertThrows(ResponseStatusException.class,()->service.decide(current,stale)).getStatusCode().value());
        service.decide(docs,request(docs.get(0),"REVIEW"));docs=service.apply(source);
        assertEquals("NEEDS_LINK",review(docs.get(0),1).status());assertEquals(10000L,review(docs.get(0),0).heldVat());
        service.removeDocument("card");docs=service.apply(source);assertEquals("NEEDS_LINK",review(docs.get(0),1).status());
    }
    @Test void repeatedCancellationCannotSubtractOriginalCandidateTwice() throws Exception {
        var service=new ImportCardCancellations(json,data.toString());
        var second=row(4,"2026-08-12",-110000,-100000L,-10000L,"C2","08000001","취소");
        var result=service.apply(List.of(doc("card",List.of(original(),cancel(),second),true))).get(0);
        assertEquals("CONFLICT",review(result,1).status());assertEquals("CONFLICT",review(result,2).status());
        assertNull(review(result,1).adjustmentVat());assertEquals(10000L,review(result,0).heldVat());
    }
    @Test void duplicateHeldCopyDoesNotCreateAnotherRefundOrConflict() throws Exception {
        var service=new ImportCardCancellations(json,data.toString());var source=doc("card",List.of(original(),cancel()),true);
        var copy=doc("copy",List.of(cancel()),true);var row=copy.analysis().rows().get(0);
        copy=new ImportAnalysis.Document(copy.file(),copy.analysis(),Map.of(),Map.of(row.annotationKey(),
                new ImportTransactionDuplicates.Review("PENDING","보류",false,"g","card/x","v","","")));
        var docs=service.apply(List.of(source,copy));assertEquals("FULL_LINKED",review(docs.get(0),1).status());
        assertTrue(docs.get(1).cancellationReviews().isEmpty());
    }
    @Test void crossMonthDatesStayUnchangedAndAdjustmentIsVisibleInCancellationMonthWithReviewFlag() throws Exception {
        var service=new ImportCardCancellations(json,data.toString());
        var next=row(3,"2026-09-02",-110000,-100000L,-10000L,"C","08000001","취소");
        var docs=service.apply(List.of(doc("card",List.of(original(),next),true)));
        assertTrue(review(docs.get(0),1).crossMonth());assertTrue(review(docs.get(0),1).needsReview());
        try(var august=new XSSFWorkbook(new ByteArrayInputStream(ImportWorkbook.create(docs,"2026-08")));
            var september=new XSSFWorkbook(new ByteArrayInputStream(ImportWorkbook.create(docs,"2026-09")))) {
            assertEquals(10000d,summary(august,"공제 후보 세액 (원)"));assertEquals(-10000d,summary(september,"공제 후보 세액 (원)"));
        }
    }
    @Test void refundLabelIsNormalizedToNegativeByTheSharedPdfAndExcelRowParser() {
        var row=ImportPdfParser.tableRow(ImportFiles.Kind.CARD_PDF,Map.of("date","2026-08-11","party","가상거래처","type","환불",
                "amount","110000","supply","100000","vat","10000","currency","KRW"),1,1,"KRW");
        assertEquals(-110000L,row.amount());assertEquals(-10000L,row.vat());
    }
}
