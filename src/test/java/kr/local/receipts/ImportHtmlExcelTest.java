package kr.local.receipts;

import java.nio.charset.*;
import java.nio.file.*;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;

class ImportHtmlExcelTest {
    @TempDir Path data;
    private final tools.jackson.databind.ObjectMapper json=JsonMapper.builder().build();
    private String html(String charset) {
        return """
            <!DOCTYPE html><html><head><meta http-equiv="Content-Type" content="text/html; charset=%s">
            <script>throw new Error('must not execute')</script></head><body><table>
            <tr><th colspan="10">종합소득세 이용내역</th></tr>
            <tr><td colspan="10">조회기간 안내</td></tr>
            <tr><th>이용일</th><th>확정일</th><th>카드구분</th><th colspan="2">카드명 (카드번호 뒤 4자리)</th>
            <th>가맹점명</th><th>사업자번호</th><th>승인번호</th><th>할부 개월</th><th>이용금액</th></tr>
            <tr><td>2026년 11월 03일</td><td>2026년 12월 05일</td><td>본인</td><td colspan="2">가상 개인카드</td>
            <td>가상&amp;상점</td><td>000-00-00029</td><td>00001234</td><td>일시불</td><td>110,000&nbsp;</td></tr>
            <tr><td colspan="9">합계</td><td>110,000</td></tr></table></body></html>
            """.formatted(charset);
    }
    @Test void issuerHtmlRegistersUnmodifiedAndUsesPurchaseDateAndTextIdentifiersWithoutEstimatingTax() throws Exception {
        var files=new ImportFiles(json,data.toString());var service=new ImportAnalysis(files,json,data.toString());
        byte[] bytes=("\r\n".repeat(60)+html("utf-8")).getBytes(StandardCharsets.UTF_8);
        var file=files.upload(ImportFiles.Kind.CARD_PDF,new MockMultipartFile("file","issuer.xls","application/vnd.ms-excel",bytes));
        assertArrayEquals(bytes,Files.readAllBytes(files.original(file.id())));
        var result=service.analyze(file.id());assertEquals(1,result.rows().size());var row=result.rows().get(0);
        assertEquals("2026-11-03",row.date());assertEquals("가상&상점",row.party());
        assertEquals("000-00-00029",row.businessNumber());assertEquals("00001234",row.reference());
        assertEquals(110000L,row.amount());assertNull(row.supply());assertNull(row.vat());
        assertEquals("",row.currency());assertEquals("REVIEW",result.status());
        assertTrue(row.warning().contains("통화 미확인"));
        assertThrows(ImportFiles.DuplicateFileException.class,()->files.upload(ImportFiles.Kind.CARD_PDF,
                new MockMultipartFile("file","renamed.xls","application/octet-stream",bytes)));
    }
    @Test void metaCharsetAndBomAreRespectedAndMergedCellsRemainText() throws Exception {
        for(String charset:List.of("EUC-KR","UTF-16")){
            byte[] bytes=html(charset).getBytes(Charset.forName(charset));
            try(var book=ImportSpreadsheet.open(bytes)){
                var sheet=book.getSheetAt(0);
                assertEquals("가상&상점",sheet.getRow(3).getCell(5).getStringCellValue());
                assertEquals("00001234",sheet.getRow(3).getCell(7).getStringCellValue());
                assertNull(sheet.getRow(3).getCell(4));
            }
        }
    }
    @Test void nestedLayoutTablesDoNotDuplicateTransactionsAndRowspanDoesNotShiftColumns() throws Exception {
        String source="<html><table><tr><td><table><tr><td rowspan='2'>거래일</td><td>금액</td></tr>"
                +"<tr><td>11000</td></tr></table></td></tr></table></html>";
        try(var book=ImportSpreadsheet.open(source.getBytes(StandardCharsets.UTF_8))){
            assertEquals(1,book.getNumberOfSheets());
            assertEquals("11000",book.getSheetAt(0).getRow(1).getCell(1).getStringCellValue());
            assertNull(book.getSheetAt(0).getRow(1).getCell(0));
        }
    }
    @Test void sameHtmlReaderSupportsAccountsAndInvoicesAndPreservesLiteralFormulaText() throws Exception {
        var files=new ImportFiles(json,data.toString());var service=new ImportAnalysis(files,json,data.toString());
        String account="<html><table><tr><th>거래일자</th><th>입금액</th><th>출금액</th><th>통화</th><th>적요</th></tr>"
                +"<tr><td>2026-11-03</td><td>1000</td><td>0</td><td>KRW</td><td>=1+1</td></tr></table></html>";
        var file=files.upload(ImportFiles.Kind.ACCOUNT_PDF,new MockMultipartFile("file","account.xls","text/html",account.getBytes(StandardCharsets.UTF_8)));
        var row=service.analyze(file.id()).rows().get(0);assertEquals(1000L,row.deposit());assertEquals("=1+1",row.description());
        String invoice="<table><tr><th>작성일자</th><th>공급자상호</th><th>공급자사업자등록번호</th><th>문서번호</th><th>공급가액</th><th>부가세</th><th>합계금액</th></tr>"
                +"<tr><td>2026-11-03</td><td>가상상점</td><td>000-00-00029</td><td>00001234</td><td>10000</td><td>1000</td><td>11000</td></tr></table>";
        file=files.upload(ImportFiles.Kind.TAX_INVOICE,new MockMultipartFile("file","invoice.xls","text/html",invoice.getBytes(StandardCharsets.UTF_8)),"매입");
        row=service.analyze(file.id()).rows().get(0);assertEquals("매입",row.type());assertEquals(1000L,row.vat());assertEquals("00001234",row.reference());
    }
    @Test void nonTabularHtmlBrokenOfficeFilesAndExcessiveSpansAreRejectedBeforeSaving() throws Exception {
        var files=new ImportFiles(json,data.toString());
        for(String content:List.of("<html><body>표 없는 오류 페이지</body></html>","not an Excel file",html("utf-8").replace("colspan=\"10\"","colspan=\"1001\""))){
            assertThrows(ResponseStatusException.class,()->files.upload(ImportFiles.Kind.CARD_PDF,
                    new MockMultipartFile("file","bad.xls","application/vnd.ms-excel",content.getBytes(StandardCharsets.UTF_8))));
        }
        assertTrue(files.list().isEmpty());
    }
}
