package kr.local.receipts;

import java.nio.file.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class ImportSamsungCardTest {
    @TempDir Path data;
    @Test void samsungBusinessCardHeadersUseSalesDateAndRecordedVat() throws Exception {
        Path original=data.resolve("samsung.xlsx");
        try(var book=new XSSFWorkbook()){
            var sheet=book.createSheet("개인사업자용 카드 이용내역");
            String[] headers={"매출상품명","카드종류명","할부개월수","매출일자","접수일자","매출금액(원)","부가세(원)","카드번호","이용자","가맹점명","가맹점번호","사업자등록번호","승인번호"};
            var header=sheet.createRow(0);
            for(int i=0;i<headers.length;i++)header.createCell(i).setCellValue(headers[i]);
            String[] dates={"20250605","20250630","20250624"},received={"20250606","20250701","20250628"};
            for(int i=0;i<3;i++){
                var row=sheet.createRow(i+1);
                row.createCell(0).setCellValue("일시불");row.createCell(1).setCellValue("신용");row.createCell(2).setCellValue("0");
                row.createCell(3).setCellValue(dates[i]);row.createCell(4).setCellValue(received[i]);
                row.createCell(5).setCellValue(i==0?1900:11000);
                if(i<2)row.createCell(6).setCellValue(i==0?173:0);
                row.createCell(7).setCellValue("000000******0000");row.createCell(8).setCellValue("본인");
                row.createCell(9).setCellValue("가상가맹점"+i);row.createCell(10).setCellValue("001234567");
                row.createCell(11).setCellValue("0123456789");row.createCell(12).setCellValue("0012345"+i);
            }
            try(var out=Files.newOutputStream(original)){book.write(out);}
        }
        byte[] before=Files.readAllBytes(original);
        var parsed=ImportExcelParser.parse(ImportFiles.Kind.CARD_PDF,original,"");
        assertTrue(parsed.issues().isEmpty(),parsed.issues().toString());assertEquals(3,parsed.rows().size());
        var first=parsed.rows().get(0);
        assertEquals("2025-06-05",first.date());assertEquals("가상가맹점0",first.party());
        assertEquals(1900L,first.amount());assertEquals(173L,first.vat());assertNull(first.supply());
        assertEquals("KRW",first.currency());assertEquals("0123456789",first.businessNumber());assertEquals("00123450",first.reference());
        assertEquals("2025-06-30",parsed.rows().get(1).date());
        assertEquals(0L,parsed.rows().get(1).vat());assertNull(parsed.rows().get(2).vat());
        assertTrue(parsed.rows().stream().allMatch(row->ImportWorkbook.included(row,"2025-06")));
        assertArrayEquals(before,Files.readAllBytes(original));
    }
    @Test void salesAmountAliasIsLimitedToCardStatements(){
        assertEquals("amount",ImportPdfParser.headerKey("매출금액(원)",ImportFiles.Kind.CARD_PDF));
        assertEquals("",ImportPdfParser.headerKey("매출금액(원)",ImportFiles.Kind.ACCOUNT_PDF));
        assertEquals("",ImportPdfParser.headerKey("매출금액(원)",ImportFiles.Kind.TAX_INVOICE));
    }
}
