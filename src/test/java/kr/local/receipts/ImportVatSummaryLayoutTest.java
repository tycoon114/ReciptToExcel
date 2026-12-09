package kr.local.receipts;

import java.io.*;
import java.util.*;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ImportVatSummaryLayoutTest {
    private XSSFWorkbook fixture(int cards,Long cardCandidate,long invoiceCandidate){
        var book=new XSSFWorkbook();var sheet=book.createSheet("부가세 요약");
        Object[][] source={{"항목","금액 / 건수","안내"},{"조회 범위","2026-11",""},{"카드 거래",cards,""},
            {"공제 후보 세액 (원)",cardCandidate,""},{"매입 세금계산서 공제 후보 소계 (원)",invoiceCandidate,""},
            {"불공제 분류 세액 (원)",cards==0?null:1000L,""},{"매입 세금계산서 불공제 검토 세액 (원)",2000L,""},
            {"취소 검토 보류 후보 (원)",3000L,""},{"중복 공제 보류 후보 (원)",4000L,""},{"중복 제외 세액 (원)",5000L,""}};
        for(int i=0;i<source.length;i++){var row=sheet.createRow(i);for(int col=0;col<3;col++){var cell=row.createCell(col);var value=source[i][col];if(value instanceof Number number)cell.setCellValue(number.doubleValue());else cell.setCellValue(Objects.toString(value,""));}}
        ImportVatSummaryLayout.apply(book);return book;
    }
    private int detailRow(XSSFWorkbook book,String label){
        for(var row:book.getSheet("부가세 요약"))if(label.equals(row.getCell(0).toString()))return row.getRowNum();throw new AssertionError(label);
    }
    @Test void savedSummaryUsesSumOfExistingAdjustedSubtotalsAndKeepsExclusionsSeparate() throws Exception {
        byte[] saved;
        try(var book=fixture(1,3000L,5000);var out=new ByteArrayOutputStream()){book.write(out);saved=out.toByteArray();}
        try(var book=new XSSFWorkbook(new ByteArrayInputStream(saved))){
            var sheet=book.getSheet("부가세 요약");
            assertEquals(3000d,sheet.getRow(3).getCell(1).getNumericCellValue());
            assertEquals(5000d,sheet.getRow(4).getCell(1).getNumericCellValue());
            var total=sheet.getRow(5).getCell(1);assertEquals(CellType.FORMULA,total.getCellType());
            assertTrue(total.getCellFormula().contains("SUM(B4:B5)"));assertEquals(8000d,total.getNumericCellValue());
            assertEquals(1000d,sheet.getRow(7).getCell(1).getNumericCellValue());assertEquals(2000d,sheet.getRow(8).getCell(1).getNumericCellValue());
            assertEquals(3000d,sheet.getRow(9).getCell(1).getNumericCellValue());assertEquals(4000d,sheet.getRow(10).getCell(1).getNumericCellValue());assertEquals(5000d,sheet.getRow(11).getCell(1).getNumericCellValue());
            assertTrue(sheet.getRow(2).getCell(0).toString().contains("확정 환급액이 아닙니다"));
            assertEquals(32,book.getFontAt(total.getCellStyle().getFontIndex()).getFontHeightInPoints());
            assertEquals("항목",sheet.getRow(ImportVatSummaryLayout.DETAIL_START).getCell(0).toString());
            assertEquals(3000d,sheet.getRow(detailRow(book,"공제 후보 세액 (원)")).getCell(1).getNumericCellValue());
            // Changing the existing subtotal updates the displayed total without changing the dashboard's rules.
            sheet.getRow(detailRow(book,"공제 후보 세액 (원)")).getCell(1).setCellValue(-2000);
            var evaluator=book.getCreationHelper().createFormulaEvaluator();evaluator.clearAllCachedResultValues();evaluator.evaluateFormulaCell(total);
            assertEquals(3000d,total.getNumericCellValue());
        }
    }
    @Test void unreviewedCardAmountsAreNotPresentedAsZero() throws Exception {
        try(var book=fixture(1,null,5000)){
            var sheet=book.getSheet("부가세 요약");assertEquals("미검토",sheet.getRow(3).getCell(1).getStringCellValue());
            assertEquals("미검토",sheet.getRow(5).getCell(1).getStringCellValue());
        }
        try(var book=fixture(0,null,5000)){
            var sheet=book.getSheet("부가세 요약");assertEquals(0d,sheet.getRow(3).getCell(1).getNumericCellValue());assertEquals(5000d,sheet.getRow(5).getCell(1).getNumericCellValue());
        }
    }
    @Test void emptyExportStillContainsEvaluatedZeroTotal() throws Exception {
        try(var book=new XSSFWorkbook(new ByteArrayInputStream(ImportWorkbook.create(List.of(),"2026-11")))){
            assertEquals("통합내역",book.getSheetAt(0).getSheetName());
            var total=book.getSheet("부가세 요약").getRow(5).getCell(1);assertEquals(CellType.FORMULA,total.getCellType());assertEquals(0d,total.getNumericCellValue());
        }
    }
}
