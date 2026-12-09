package kr.local.receipts;

import java.io.ByteArrayInputStream;
import java.nio.file.Path;
import java.util.*;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;

class ImportReviewWorkbookTest {
    @TempDir Path data;
    private ImportAnalysis.Transaction row(int line,String date,String type,String reference,String original,long amount,long supply,long vat) {
        return new ImportAnalysis.Transaction(1,line,date,"12:00:00","가상상점","000-00-00029",type,reference,original,amount,supply,vat,null,null,null,"사무용품","KRW","");
    }
    private ImportAnalysis.Document doc(String id,ImportFiles.Kind kind,String uploaded,List<ImportAnalysis.Transaction> rows,boolean tax) {
        var file=new ImportFiles.Entry(id,kind,id+".xlsx",1,"application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",0,uploaded,"매입");
        var original=rows.get(0);
        var review=new ImportAnalysis.CardReview(original.page(),original.line(),"","0000000029","TEST",null,
                new VatDeductionReview.Result("CANDIDATE","공제 후보","샘플","SAMPLE","test"),original.vat(),"now","");
        var annotations=new LinkedHashMap<String,ImportAnnotations.Value>();
        for(var row:rows)annotations.put(row.annotationKey(),new ImportAnnotations.Value("사무용품","업무용","","now","revision"));
        return new ImportAnalysis.Document(file,new ImportAnalysis.Result(id,"READY","now",rows,List.of(),tax?List.of(review):List.of()),annotations);
    }
    private int column(Sheet sheet,String name){for(var cell:sheet.getRow(0))if(name.equals(cell.getStringCellValue()))return cell.getColumnIndex();throw new AssertionError(name);}
    private long number(Row row,Sheet sheet,String name){return (long)row.getCell(column(sheet,name)).getNumericCellValue();}
    private double summary(XSSFWorkbook book,String label){for(var row:book.getSheet("부가세 요약"))if(label.equals(row.getCell(0).getStringCellValue()))return row.getCell(1).getNumericCellValue();throw new AssertionError(label);}
    @Test void mixedReviewsShareOneFilterableSheetAndPreserveTotalsAndCounterpartDetails() throws Exception {
        var json=JsonMapper.builder().build();
        var purchase=row(2,"2026-11-10","사용","AUTH-1","",55000,50000,5000);
        var cancel=row(3,"2026-11-11","취소","CANCEL-1","AUTH-1",-22000,-20000,-2000);
        var invoice=row(2,"2026-11-10","매입","INV-1","",55000,50000,5000);
        var card=doc("card",ImportFiles.Kind.CARD_PDF,"2026-11-01",List.of(purchase,cancel),true);
        var copy=doc("copy",ImportFiles.Kind.CARD_PDF,"2026-11-02",List.of(purchase),true);
        var bill=doc("invoice",ImportFiles.Kind.TAX_INVOICE,"2026-11-03",List.of(invoice),false);
        var duplicates=new ImportTransactionDuplicates(json,data.toString());
        var cancellations=new ImportCardCancellations(json,data.toString());
        var vat=new ImportVatDuplicates(json,data.toString());
        var source=cancellations.apply(duplicates.apply(List.of(card,copy,bill)));
        var reviewed=vat.apply(source);
        var group=reviewed.stream().flatMap(x->x.vatDuplicateReviews().values().stream()).findFirst().orElseThrow();
        vat.decide(reviewed,new ImportVatDuplicates.Request(group.groupId(),"SEPARATE",group.version()));reviewed=vat.apply(source);
        try(var book=new XSSFWorkbook(new ByteArrayInputStream(ImportWorkbook.create(reviewed,"2026-11")))){
            assertEquals(9,book.getNumberOfSheets());assertNull(book.getSheet("중복검토"));assertNull(book.getSheet("중복공제 검토"));assertNull(book.getSheet("취소환불 검토"));
            var sheet=book.getSheet("검토내역");assertEquals("검토내역",book.getSheetAt(2).getSheetName());assertTrue(sheet.getCTWorksheet().isSetAutoFilter());
            var counts=new HashMap<String,Integer>();
            for(int i=1;i<=sheet.getLastRowNum();i++){
                var row=sheet.getRow(i);String kind=row.getCell(column(sheet,"검토 구분")).getStringCellValue();counts.merge(kind,1,Integer::sum);
                assertEquals("KRW",row.getCell(column(sheet,"통화")).getStringCellValue());
                assertFalse(row.getCell(column(sheet,"원본 파일")).getStringCellValue().isBlank());
                assertFalse(row.getCell(column(sheet,"비교 대상")).getStringCellValue().isBlank());
                if("거래 중복".equals(kind)&&"보류".equals(row.getCell(column(sheet,"집계 반영")).getStringCellValue())){
                    assertEquals(55000,number(row,sheet,"거래금액"));assertEquals("필요",row.getCell(column(sheet,"검토 필요")).getStringCellValue());
                }
                if("취소·환불".equals(kind)){
                    assertEquals(-22000,number(row,sheet,"거래금액"));assertEquals(-2000,number(row,sheet,"취소 조정 세액"));assertEquals(3000,number(row,sheet,"조정 후 공제 후보"));
                    assertEquals("2026-11-10",row.getCell(column(sheet,"원거래일")).getStringCellValue());assertEquals(55000,number(row,sheet,"원사용액"));
                }
            }
            assertEquals(Map.of("거래 중복",2,"중복 공제",3,"취소·환불",1),counts);
            assertEquals(3,book.getSheet("통합내역").getLastRowNum());
            assertEquals(3000d,summary(book,"공제 후보 세액 (원)"));assertEquals(8000d,summary(book,"중복 공제 조정 후 공제 후보 합계 (원)"));
            assertEquals(3000d,book.getSheet("부가세 요약").getRow(3).getCell(1).getNumericCellValue());
            assertEquals(5000d,book.getSheet("부가세 요약").getRow(4).getCell(1).getNumericCellValue());
            assertEquals(8000d,book.getSheet("부가세 요약").getRow(5).getCell(1).getNumericCellValue());
        }
        assertEquals(55000L,purchase.amount());assertEquals(-22000L,cancel.amount());
    }
}
