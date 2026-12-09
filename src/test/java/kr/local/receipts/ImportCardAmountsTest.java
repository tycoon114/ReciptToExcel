package kr.local.receipts;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockMultipartFile;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;

class ImportCardAmountsTest {
    @TempDir Path data;
    private ImportAnalysis.Transaction row(Long total,Long supply,Long vat){
        return new ImportAnalysis.Transaction(1,2,"2025-06-05","","가상문구","0000000015","사용","00123456","",total,supply,vat,null,null,null,"사무용품","KRW","","샘플")
            .withCardAmountInput(new ImportCardAmounts.Input("","",false));
    }
    @Test void differencesAreDerivedSeparatelyAndDoNotChangeFingerprint(){
        var source=row(1900L,null,173L);var completion=source.amountCompletion();
        assertEquals("COMPLETED",completion.code());assertEquals(1727L,source.effectiveSupply());assertEquals(173L,source.effectiveVat());
        assertNull(source.supply());assertEquals(173L,source.vat());assertEquals("COMPLETED",source.amountValidation().code());assertNull(source.amountValidation().difference());
        assertEquals(source.annotationKey(),source.withCardAmountInput(null).annotationKey());
        var other=row(11000L,10000L,null);assertEquals(1000L,other.effectiveVat());assertNull(other.vat());
        assertEquals(0L,row(11000L,11000L,null).effectiveVat());
        assertEquals(-1000L,row(-11000L,-10000L,null).effectiveVat());
        assertEquals("ORIGINAL",row(11000L,10000L,1000L).amountCompletion().code());
        assertEquals("MISMATCH",row(11000L,9000L,1000L).amountValidation().code());
        assertNull(row(11000L,null,null).effectiveVat());assertNull(row(null,10000L,null).effectiveVat());
        assertEquals("INVALID",row(100L,null,101L).amountCompletion().code());
        assertEquals("INVALID",row(-100L,null,10L).amountCompletion().code());
        assertEquals("OUT_OF_RANGE",row(Long.MAX_VALUE,Long.MIN_VALUE,null).amountCompletion().code());
    }
    @Test void exemptAndServiceChargesBlockCompletionIncludingUnrecognizedChargeValues(){
        for(var input:List.of(new ImportCardAmounts.Input("1000","",false),new ImportCardAmounts.Input("","500",false),
                new ImportCardAmounts.Input("확인 필요","",false),new ImportCardAmounts.Input("","",true))){
            var source=row(11000L,null,1000L).withCardAmountInput(input);
            assertEquals("BLOCKED",source.amountCompletion().code());assertNull(source.effectiveSupply());
            assertEquals("MISSING",source.amountValidation().code());
        }
        assertEquals("COMPLETED",row(11000L,null,1000L).withCardAmountInput(new ImportCardAmounts.Input("0","0",false)).amountCompletion().code());
        assertEquals("BLOCKED",row(11000L,null,1000L).withCardAmountInput(ImportCardAmounts.input(Map.of("description","면세 포함"))).amountCompletion().code());
    }
    @Test void cardExcelPersistenceVatReviewAndExportUseDerivedValuesButKeepRawBlanks() throws Exception {
        byte[] bytes;
        try(var book=new XSSFWorkbook();var out=new ByteArrayOutputStream()){
            var sheet=book.createSheet("카드 금액 보완");String[] headers={"매출일자","가맹점명","사업자등록번호","매출금액(원)","공급가액(원)","부가세(원)","면세금액(원)","봉사료(원)","적요","승인번호"};
            var header=sheet.createRow(0);for(int i=0;i<headers.length;i++)header.createCell(i).setCellValue(headers[i]);
            Object[][] values={{"20250605","가상문구","0000000015",1900,null,173,null,null,"사무용품","00123456"},
                {"20250606","가상문구2","0000000015",11000,10000,null,null,null,"사무용품","00123457"},
                {"20250607","가상혼합","0000000015",11000,null,1000,1000,null,"사무용품","00123458"},
                {"20250608","가상봉사료","0000000015",11000,10000,null,null,500,"사무용품","00123459"}};
            for(int n=0;n<values.length;n++){var r=sheet.createRow(n+1);for(int i=0;i<values[n].length;i++)if(values[n][i]!=null){var c=r.createCell(i);if(values[n][i] instanceof Number number)c.setCellValue(number.doubleValue());else c.setCellValue(values[n][i].toString());}}
            book.write(out);bytes=out.toByteArray();
        }
        var json=JsonMapper.builder().build();var files=new ImportFiles(json,data.toString());var analysis=new ImportAnalysis(files,json,data.toString());
        var entry=files.upload(ImportFiles.Kind.CARD_PDF,new MockMultipartFile("file","card.xlsx","application/octet-stream",bytes));
        var result=analysis.analyze(entry.id());assertEquals(4,result.rows().size());
        var source=result.rows().get(0);assertNull(source.supply());assertEquals(1727L,source.effectiveSupply());
        assertEquals("BLOCKED",result.rows().get(2).amountCompletion().code());assertEquals("BLOCKED",result.rows().get(3).amountCompletion().code());
        var lookup=new NtsBusinessLookup.Result("0000000015","FOUND","01","계속사업자","01","일반과세자","","","","","2025-06-09T00:00:00Z");
        var value=new ImportAnnotations.Value("사무용품","업무용","","now","r");
        var decision=ImportCardVat.evaluate(source,lookup,"",value);assertEquals("CANDIDATE",decision.code());assertTrue(decision.reason().contains("차액 보완"));
        assertEquals("CANDIDATE",ImportCardVat.evaluate(result.rows().get(1),lookup,"",value).code());
        assertEquals("AMOUNT_COMPLETION_HELD",ImportCardVat.evaluate(result.rows().get(2),lookup,"",value).rule());
        var doc=new ImportAnalysis.Document(entry,result);
        var reloaded=new ImportAnalysis(files,json,data.toString()).list().get(0);
        assertEquals(source,reloaded.analysis().rows().get(0));
        assertTrue(json.readTree(Files.readString(data.resolve("import-analysis/"+entry.id()+".json"))).path("rows").get(0).path("supply").isNull());
        assertArrayEquals(bytes,Files.readAllBytes(files.original(entry.id())));
        try(var book=new XSSFWorkbook(new ByteArrayInputStream(ImportWorkbook.create(List.of(doc),"2025-06")))){
            for(String name:List.of("통합내역","카드내역","카드 부가세 검토")){
                var sheet=book.getSheet(name);assertEquals(1727d,sheet.getRow(1).getCell(column(sheet,"검토 적용 공급가액")).getNumericCellValue());
                assertEquals(173d,sheet.getRow(1).getCell(column(sheet,"검토 적용 부가세")).getNumericCellValue());
                assertEquals("차액 보완",sheet.getRow(1).getCell(column(sheet,"금액 보완 상태")).getStringCellValue());
                assertEquals("차액 보완 보류",sheet.getRow(3).getCell(column(sheet,"금액 보완 상태")).getStringCellValue());
            }
            var sheet=book.getSheet("카드내역");assertEquals("",sheet.getRow(1).getCell(column(sheet,"공급가액")).getStringCellValue());
            assertEquals("",sheet.getRow(2).getCell(column(sheet,"부가세")).getStringCellValue());
        }
    }
    private int column(Sheet sheet,String name){for(var cell:sheet.getRow(0))if(name.equals(cell.toString()))return cell.getColumnIndex();throw new AssertionError(name);}
}
