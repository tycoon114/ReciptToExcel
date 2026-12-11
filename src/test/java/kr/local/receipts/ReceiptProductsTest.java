package kr.local.receipts;

import static org.junit.jupiter.api.Assertions.*;
import java.io.ByteArrayInputStream;
import java.util.*;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

class ReceiptProductsTest {
    LedgerRepository repo;
    DriverManagerDataSource source;
    private static final String TEXT="테스트 식당\n상품명 단가 수량 금액\n갈비정식 11,000 1 11,000\n제육정식 10,000 1 10,000\n합계 21,000\n부가세 1,909";

    @BeforeEach void setup(){
        source=new DriverManagerDataSource("jdbc:h2:mem:products-"+UUID.randomUUID()+";DB_CLOSE_DELAY=-1","sa","");
        new ResourceDatabasePopulator(new ClassPathResource("schema.sql")).execute(source);
        repo=new LedgerRepository(new JdbcTemplate(source));
    }
    ReceiptAnalyzer.Analysis analysis(String text){
        return new ReceiptAnalyzer.Analysis("2026-10-16","테스트 식당","복리후생비","직원 식사",21000L,19091L,1909L,
                "법인카드","","OCR_RULES","",text,"00001234","","12:00:00","");
    }
    Expense insert(){return repo.insert(analysis(TEXT),null,null,UUID.randomUUID().toString());}
    ExpenseInput input(Expense e,String names,Boolean edited){
        return new ExpenseInput(e.receiptDate(),e.vendor(),e.category(),e.description(),e.amount(),e.supplyAmount(),e.vatAmount(),
                e.paymentMethod(),e.ownerName(),e.department(),e.note(),"CONFIRMED",e.version(),e.approvalNumber(),
                e.businessNumber(),e.receiptTime(),e.vendorAddress(),null,names,edited);
    }

    @Test void extractsNamesAndKeepsProductNumbersAndWrappedRows(){
        assertEquals("갈비정식\n제육정식",ReceiptProductParser.extract(TEXT));
        assertEquals("프라임2단테이블 블랙\n일회용 수세미 50매",ReceiptProductParser.extract(
                "상품명\n단가 수량 금액\n프라임2단테이블\n블랙 18,900 1 18,900\n일회용 수세미 50매 6,980 1 6,980\n총품목수량 2\n결제금액 25,880"));
        assertEquals("스프라이트(L) 교환",ReceiptProductParser.extract("품명 수량 금액\n스프라이트(L) 교환 1 0\n합계 0"));
        assertEquals("카페라떼\n샌드위치",ReceiptProductParser.extract("판매영수증\nTEL 02 123\n카페라떼 1 4,500\n샌드위치 1 6,000\n결제금액 10,500"));
    }
    @Test void doesNotTreatMerchantTotalsOrDiscountAsProducts(){
        assertEquals("",ReceiptProductParser.extract("테스트 식당\n합계 21,000\n부가세 1,909"));
        assertEquals("공책",ReceiptProductParser.extract("품명 단가 수량 금액\n공책 1,000 1 1,000\n할인 -100\n합계 900\n승인번호 12345678"));
    }
    @Test void unchangedAutomaticNamesRefreshButManualNamesSurviveRereadAndOldRequests(){
        Expense e=insert();assertEquals("갈비정식\n제육정식",e.productNames());assertFalse(e.productNamesEdited());
        e=repo.update(e.id(),input(e,e.productNames(),false));assertFalse(e.productNamesEdited());
        String newer="상품명 단가 수량 금액\n비빔밥 21,000 1 21,000\n합계 21,000";
        e=repo.reanalyze(e.id(),e.version(),analysis(newer),false);assertEquals("비빔밥",e.productNames());
        e=repo.update(e.id(),input(e,"갈비정식 (직접 확인)",true));
        e=repo.reanalyze(e.id(),e.version(),analysis(TEXT),false);
        assertEquals("갈비정식 (직접 확인)",e.productNames());assertEquals("갈비정식\n제육정식",e.products().extracted());
        e=repo.update(e.id(),input(e,null,null));assertEquals("갈비정식 (직접 확인)",e.productNames());
        assertEquals(21000L,e.amount());assertEquals(19091L,e.supplyAmount());assertEquals(1909L,e.vatAmount());
        new ResourceDatabasePopulator(new ClassPathResource("schema.sql")).execute(source);
        assertEquals(e.productNames(),repo.get(e.id()).productNames());
    }
    @Test void intentionalBlankAndStaleVersionArePreserved(){
        Expense e=insert();Expense saved=repo.update(e.id(),input(e,"",true));
        assertThrows(org.springframework.web.server.ResponseStatusException.class,()->repo.update(e.id(),input(e,"stale",true)));
        saved=repo.reanalyze(saved.id(),saved.version(),analysis(TEXT),false);
        assertEquals("",saved.productNames());assertTrue(saved.productNamesEdited());
    }
    @Test void exportsNamesAsTextWithoutChangingMoneyOrSharedGoogleColumns()throws Exception{
        Expense e=insert();e=repo.update(e.id(),input(e,"=HYPERLINK(\"https://example.com\",\"품명\")\n제육정식",true));
        try(var book=new XSSFWorkbook(new ByteArrayInputStream(new ExcelExporter().export(List.of(e),false)))){
            var sheet=book.getSheet("지출장부");var cell=sheet.getRow(4).getCell(ExcelExporter.PRODUCT_NAMES_COLUMN);
            assertEquals("구입 품명",sheet.getRow(3).getCell(ExcelExporter.PRODUCT_NAMES_COLUMN).getStringCellValue());
            assertEquals(CellType.STRING,cell.getCellType());assertEquals(e.productNames(),cell.getStringCellValue());
            assertFalse(sheet.isColumnHidden(ExcelExporter.PRODUCT_NAMES_COLUMN));
            assertEquals(ExcelExporter.column("지출일자")+1,ExcelExporter.column("거래시간"));
            assertFalse(sheet.isColumnHidden(ExcelExporter.column("거래시간")));
            assertEquals(ExcelExporter.column("적요")+1,ExcelExporter.PRODUCT_NAMES_COLUMN);
            assertEquals(ExcelExporter.PRODUCT_NAMES_COLUMN+1,ExcelExporter.column("거래처주소"));
            assertFalse(sheet.isColumnHidden(ExcelExporter.column("거래처주소")));
            assertFalse(sheet.isColumnHidden(ExcelExporter.column("비고")));
            assertEquals("비고",sheet.getRow(3).getCell(sheet.getRow(3).getLastCellNum()-1).getStringCellValue());
            assertEquals(21000d,sheet.getRow(4).getCell(ExcelExporter.column("총금액(원)")).getNumericCellValue());
            assertEquals(21000d,sheet.getRow(6).getCell(ExcelExporter.column("총금액(원)")).getNumericCellValue());
            assertEquals(ExcelExporter.HEADERS.size(),ExcelExporter.values(e).size());
        }
    }
}
