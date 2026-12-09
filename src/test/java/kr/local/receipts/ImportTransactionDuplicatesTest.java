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

class ImportTransactionDuplicatesTest {
    @TempDir Path data;
    private final tools.jackson.databind.ObjectMapper json=JsonMapper.builder().build();
    private ImportAnalysis.Transaction row(int line,String time,String party,long amount) {
        return new ImportAnalysis.Transaction(1,line,"2026-11-10",time,party,"000-00-00015","매입","00123456","",
                amount,55455L,5545L,null,61000L,1000000L,"원본 적요","KRW","", "원본 시트");
    }
    private ImportAnalysis.Document doc(String id,ImportFiles.Kind kind,List<ImportAnalysis.Transaction> rows) {
        var file=new ImportFiles.Entry(id,kind,id+".xlsx",1,"application/x-receipt-generated-test",0,
                "2026-11-30T00:00:0"+(id.equals("old")?"0":id.equals("new")?"1":"2")+"Z",kind==ImportFiles.Kind.TAX_INVOICE?"매입":"");
        var taxes=kind==ImportFiles.Kind.CARD_PDF?rows.stream().map(row->new ImportAnalysis.CardReview(row.page(),row.line(),row.sheet(),row.businessNumber(),"TEST",null,
                new VatDeductionReview.Result("CANDIDATE","공제 후보","테스트","TEST","test"),5545L,"","")).toList():List.<ImportAnalysis.CardReview>of();
        return new ImportAnalysis.Document(file,new ImportAnalysis.Result(id,"READY","2026-11-30T00:00:03Z",rows,List.of(),taxes));
    }
    private ImportAnalysis.Document find(List<ImportAnalysis.Document> docs,String id){return docs.stream().filter(doc->doc.file().id().equals(id)).findFirst().orElseThrow();}
    private ImportTransactionDuplicates.Review review(ImportAnalysis.Document doc,int index){return ImportTransactionDuplicates.review(doc,doc.analysis().rows().get(index));}
    private long count(List<ImportAnalysis.Document> docs){return docs.stream().mapToLong(doc->doc.analysis().rows().stream().filter(row->ImportTransactionDuplicates.included(doc,row)).count()).sum();}
    private ImportTransactionDuplicates.Request choice(ImportAnalysis.Document doc,String action){
        var row=doc.analysis().rows().get(0);var review=review(doc,0);
        return new ImportTransactionDuplicates.Request(ImportTransactionDuplicates.member(doc.file().id(),row.annotationKey()),review.representative(),action,review.version());
    }
    @Test void changedFileKeepsNewRowsAndHoldsOnlyOverlappingRowsAcrossAllKinds() throws Exception {
        for(var kind:List.of(ImportFiles.Kind.CARD_PDF,ImportFiles.Kind.ACCOUNT_PDF,ImportFiles.Kind.TAX_INVOICE)){
            var service=new ImportTransactionDuplicates(json,data.resolve(kind.name()).toString());
            var old=doc("old",kind,List.of(row(2,"12:30:00","가상 거래처",61000)));
            var added=doc("new",kind,List.of(row(99,"12:30:00","가상거래처",61000),row(100,"13:00:00","다른 거래처",22000)));
            var result=service.apply(List.of(added,old));
            assertEquals(2,count(result));assertTrue(review(find(result,"old"),0).included());
            assertEquals("PENDING",review(find(result,"new"),0).status());assertFalse(review(find(result,"new"),0).included());
            assertNull(review(find(result,"new"),1));assertEquals(added.analysis().rows(),find(result,"new").analysis().rows());
        }
    }
    @Test void decisionsPersistCanBeChangedAndRejectStaleVersionsWithoutMergingRows() throws Exception {
        var service=new ImportTransactionDuplicates(json,data.toString());
        var source=List.of(doc("old",ImportFiles.Kind.CARD_PDF,List.of(row(2,"12:00:00","상호",61000))),
                doc("new",ImportFiles.Kind.CARD_PDF,List.of(row(3,"12:00:00","상호",61000))));
        var docs=service.apply(source);var stale=choice(find(docs,"new"),"SAME");
        service.decide(docs,choice(find(docs,"new"),"LATER"));
        docs=new ImportTransactionDuplicates(json,data.toString()).apply(source);
        assertEquals("LATER",review(find(docs,"new"),0).status());assertEquals(1,count(docs));
        var current=docs;
        assertEquals(409,assertThrows(ResponseStatusException.class,()->service.decide(current,stale)).getStatusCode().value());
        service.decide(docs,choice(find(docs,"new"),"SEPARATE"));docs=service.apply(source);
        assertEquals(2,count(docs));assertEquals("SEPARATE",review(find(docs,"new"),0).status());
        try(var book=new XSSFWorkbook(new ByteArrayInputStream(ImportWorkbook.create(docs,"2026-11")))){
            var sheet=book.getSheet("통합내역");assertEquals(2,sheet.getLastRowNum());
            assertEquals(61000d,sheet.getRow(1).getCell(ImportWorkbookLayout.column(sheet,"총액 / 이용금액")).getNumericCellValue());
            assertEquals(61000d,sheet.getRow(2).getCell(ImportWorkbookLayout.column(sheet,"총액 / 이용금액")).getNumericCellValue());
        }
        service.decide(docs,choice(find(docs,"new"),"SAME"));docs=service.apply(source);
        assertEquals(1,count(docs));assertEquals("SAME",review(find(docs,"new"),0).status());
        assertFalse(ImportTransactionDuplicates.pending(review(find(docs,"new"),0)));
        assertEquals(2,docs.stream().mapToInt(doc->doc.analysis().rows().size()).sum());
    }
    @Test void repeatedTransactionsWithinOriginalFileRemainButAllMatchingNewRowsAreHeld() throws Exception {
        var service=new ImportTransactionDuplicates(json,data.toString());
        var old=doc("old",ImportFiles.Kind.CARD_PDF,List.of(row(2,"","상호",61000),row(3,"","상호",61000)));
        assertEquals(2,count(service.apply(List.of(old))));
        var added=doc("new",ImportFiles.Kind.CARD_PDF,List.of(row(8,"","상호",61000),row(9,"","상호",61000),row(10,"","상호",61000)));
        var docs=service.apply(List.of(added,old));assertEquals(2,count(docs));
        assertEquals(3,find(docs,"new").duplicateReviews().values().stream().filter(ImportTransactionDuplicates::pending).count());
        assertFalse(review(find(docs,"new"),2).included());
    }
    @Test void differentPreciseTimesAndKindsAreSeparateButMissingTimeCreatesReviewOnly() throws Exception {
        var service=new ImportTransactionDuplicates(json,data.toString());
        var old=doc("old",ImportFiles.Kind.CARD_PDF,List.of(row(2,"12:30:00","상호",61000)));
        var different=doc("new",ImportFiles.Kind.CARD_PDF,List.of(row(2,"12:31:00","상호",61000)));
        assertEquals(2,count(service.apply(List.of(old,different))));
        var dateOnly=doc("new",ImportFiles.Kind.CARD_PDF,List.of(row(3,"","상호",61000)));
        var docs=service.apply(List.of(old,dateOnly));assertEquals(1,count(docs));
        assertTrue(review(find(docs,"new"),0).reason().contains("시각이 없는"));
        assertEquals(2,count(service.apply(List.of(old,doc("new",ImportFiles.Kind.TAX_INVOICE,List.of(row(3,"12:30:00","상호",61000)))))));
    }
    @Test void missingTimeInNewFileDoesNotRemoveDifferentExistingPreciseTransactions() throws Exception {
        var service=new ImportTransactionDuplicates(json,data.toString());
        var first=doc("old",ImportFiles.Kind.CARD_PDF,List.of(row(2,"12:30:00","상호",61000)));
        var second=doc("new",ImportFiles.Kind.CARD_PDF,List.of(row(3,"13:30:00","상호",61000)));
        var missing=doc("third",ImportFiles.Kind.CARD_PDF,List.of(row(4,"","상호",61000)));
        var docs=service.apply(List.of(first,second,missing));
        assertEquals(2,count(docs));assertTrue(review(find(docs,"old"),0).included());
        assertTrue(review(find(docs,"new"),0).included());assertFalse(review(find(docs,"third"),0).included());
    }
    @Test void differentTimeRootsStayIncludedButOnlyActualPairsAppearInReviewSheet() throws Exception {
        for (var kind : List.of(ImportFiles.Kind.CARD_PDF,ImportFiles.Kind.ACCOUNT_PDF)) {
            var service=new ImportTransactionDuplicates(json,data.resolve(kind.name()).toString());
            var original=doc("old",kind,List.of(row(2,"10:00:00","상호",61000)));
            var added=doc("new",kind,List.of(row(3,"10:00:00","상호",61000),row(4,"10:30:00","상호",61000)));
            var docs=service.apply(List.of(original,added));
            assertEquals(2,count(docs));
            assertTrue(ImportTransactionDuplicates.included(find(docs,"new"),added.analysis().rows().get(1)));
            for (String action : List.of("PENDING","SAME","SEPARATE","LATER")) {
                if (!action.equals("PENDING")) {
                    service.decide(docs,choice(find(docs,"new"),action));docs=service.apply(List.of(original,added));
                }
                try(var book=new XSSFWorkbook(new ByteArrayInputStream(ImportWorkbook.create(docs,"2026-11")))) {
                    assertEquals(action.equals("SEPARATE")?3:2,book.getSheet("통합내역").getLastRowNum());
                    var review=book.getSheet("검토내역");assertEquals(2,review.getLastRowNum());
                    for(int index=1;index<=review.getLastRowNum();index++)
                        assertEquals("10:00:00",review.getRow(index).getCell(20).getStringCellValue());
                }
            }
        }
    }
    @Test void invoiceReviewIncludesOnlyTheReferencedPurchaseAndCandidateWhileSaleAndRepeatStayIncluded() throws Exception {
        var service=new ImportTransactionDuplicates(json,data.toString());
        var original=doc("old",ImportFiles.Kind.TAX_INVOICE,List.of(row(2,"","상호",61000),row(3,"","상호",61000)));
        var sale=new ImportAnalysis.Transaction(1,5,"2026-11-10","","상호","000-00-00015","매출","SALE-1","",
                61000L,55455L,5545L,null,null,null,"매출 품목","KRW","","원본 시트");
        var added=doc("new",ImportFiles.Kind.TAX_INVOICE,List.of(row(4,"","상호",61000),sale));
        var docs=service.apply(List.of(original,added));
        assertEquals(3,count(docs));
        assertTrue(ImportTransactionDuplicates.included(find(docs,"new"),sale));
        for (String action : List.of("PENDING","SAME","SEPARATE","LATER")) {
            if (!action.equals("PENDING")) {
                service.decide(docs,choice(find(docs,"new"),action));docs=service.apply(List.of(original,added));
            }
            try(var book=new XSSFWorkbook(new ByteArrayInputStream(ImportWorkbook.create(docs,"2026-11")))) {
                int expected=action.equals("SEPARATE")?4:3;
                assertEquals(expected,book.getSheet("통합내역").getLastRowNum());
                assertEquals(expected,book.getSheet("세금계산서").getLastRowNum());
                var review=book.getSheet("검토내역");assertEquals(2,review.getLastRowNum());
                assertEquals("원본 시트 · 2행",review.getRow(1).getCell(17).getStringCellValue());
                assertEquals("원본 시트 · 4행",review.getRow(2).getCell(17).getStringCellValue());
            }
        }
    }
    @Test void deletingRepresentativePromotesRemainingSourceAndClearsSavedDecision() throws Exception {
        var service=new ImportTransactionDuplicates(json,data.toString());
        var old=doc("old",ImportFiles.Kind.CARD_PDF,List.of(row(2,"","상호",61000)));
        var added=doc("new",ImportFiles.Kind.CARD_PDF,List.of(row(3,"","상호",61000)));
        var docs=service.apply(List.of(old,added));service.decide(docs,choice(find(docs,"new"),"SAME"));
        service.removeDocument("old");docs=service.apply(List.of(added));assertEquals(1,count(docs));
        assertTrue(find(docs,"new").duplicateReviews().isEmpty());
        docs=service.apply(List.of(old,added));assertEquals("PENDING",review(find(docs,"new"),0).status());
    }
    @Test void workbookHoldsGrossAndVatCandidatesAndMovesHeldRowsToReviewSheet() throws Exception {
        var service=new ImportTransactionDuplicates(json,data.toString());
        var docs=service.apply(List.of(doc("old",ImportFiles.Kind.CARD_PDF,List.of(row(2,"","상호",61000))),
                doc("new",ImportFiles.Kind.CARD_PDF,List.of(row(9,"","상호",61000)))));
        try(var book=new XSSFWorkbook(new ByteArrayInputStream(ImportWorkbook.create(docs,"2026-11")))){
            assertEquals(1,book.getSheet("통합내역").getLastRowNum());
            assertEquals(1,book.getSheet("카드내역").getLastRowNum());
            assertEquals(1,book.getSheet("카드 부가세 검토").getLastRowNum());
            assertEquals(2,book.getSheet("검토내역").getLastRowNum());
            var summary=book.getSheet("부가세 요약");var values=new HashMap<String,Double>();
            for(var r:summary)if(r.getCell(1)!=null && r.getCell(1).getCellType()==org.apache.poi.ss.usermodel.CellType.NUMERIC)
                values.put(r.getCell(0).getStringCellValue(),r.getCell(1).getNumericCellValue());
            assertEquals(5545d,values.get("공제 후보 세액 (원)").doubleValue());
            assertEquals(61000d,values.get("보류 거래금액 · 법인카드 / KRW").doubleValue());
            assertEquals(1d,values.get("집계 보류 건수 · 법인카드 / KRW").doubleValue());
            assertEquals("보류",book.getSheet("검토내역").getRow(2).getCell(7).getStringCellValue());
            assertEquals(61000d,book.getSheet("검토내역").getRow(2).getCell(4).getNumericCellValue());
        }
    }
    @Test void allSourceSheetsFollowInclusionWhileReviewSheetRetainsHeldAndExcludedRows() throws Exception {
        for(var kind:List.of(ImportFiles.Kind.CARD_PDF,ImportFiles.Kind.ACCOUNT_PDF,ImportFiles.Kind.TAX_INVOICE)){
            var service=new ImportTransactionDuplicates(json,data.resolve(kind.name()).toString());
            var source=List.of(doc("old",kind,List.of(row(2,"","상호",61000))),doc("new",kind,List.of(row(3,"","상호",61000))));
            var docs=service.apply(source);
            String sheet=switch(kind){case CARD_PDF->"카드내역";case ACCOUNT_PDF->"계좌입출금";default->"세금계산서";};
            for(String action:List.of("PENDING","SAME","SEPARATE","LATER")){
                if(!action.equals("PENDING")){service.decide(docs,choice(find(docs,"new"),action));docs=service.apply(source);}
                try(var book=new XSSFWorkbook(new ByteArrayInputStream(ImportWorkbook.create(docs,"2026-11")))){
                    int expected=action.equals("SEPARATE")?2:1;
                    assertEquals(expected,book.getSheet(sheet).getLastRowNum(),kind+" / "+action);
                    assertEquals(expected,book.getSheet("통합내역").getLastRowNum());
                    assertEquals(2,book.getSheet("검토내역").getLastRowNum());
                    String state=action.equals("SAME")?"중복 제외":action.equals("SEPARATE")?"포함":"보류";
                    assertEquals(state,book.getSheet("검토내역").getRow(2).getCell(7).getStringCellValue());
                }
            }
        }
    }
    @Test void analysisApiModelRecomputesAfterSaveAndReload() throws Exception {
        var files=new ImportFiles(json,data.toString());var analysis=new ImportAnalysis(files,json,data.toString());
        var docs=analysis.saveTestMonth("2026-11",List.of(doc("old",ImportFiles.Kind.ACCOUNT_PDF,List.of(row(2,"","상호",61000))),
                doc("new",ImportFiles.Kind.ACCOUNT_PDF,List.of(row(3,"","상호",61000)))));
        assertEquals(1,count(docs));
        docs=analysis.saveDuplicateDecision(choice(find(docs,"new"),"SEPARATE"));assertEquals(2,count(docs));
        assertEquals(2,count(new ImportAnalysis(files,json,data.toString()).list()));
        assertEquals(2,docs.stream().mapToInt(doc->doc.analysis().rows().size()).sum());
    }
}
