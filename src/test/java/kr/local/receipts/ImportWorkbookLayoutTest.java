package kr.local.receipts;

import java.io.*;
import java.util.*;
import org.apache.poi.ss.usermodel.SheetVisibility;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ImportWorkbookLayoutTest {
    @Test void accountDepositWithdrawalAndBalanceStaySeparateFromVat(){
        var source=new Object[51];source[0]="2026-11-01";source[1]="계좌 입출금";source[2]="거래 상대방";
        source[6]=50000L;source[7]=30000L;source[8]=120000L;source[14]="KRW";source[15]="계좌 적요";
        source[31]="기타";source[32]="업무용";source[33]="계좌 메모";source[34]="사용자 확인 완료";
        source[35]="2026-12-09T00:00:00Z";source[17]="account.xlsx";source[18]="계좌 시트 · 2행";
        var projected=ImportWorkbookLayout.project(Collections.singletonList(source),Map.of());
        var row=projected.rows().get(0);var cells=new HashMap<String,Object>();
        for(int i=0;i<projected.headings().length;i++)cells.put(projected.headings()[i],row[i]);
        assertEquals(50000L,cells.get("계좌 입금액"));assertEquals(30000L,cells.get("계좌 출금액"));assertEquals(120000L,cells.get("계좌 잔액"));
        assertNull(cells.get("검토 적용 공급가액"));assertNull(cells.get("검토 적용 부가세"));assertNull(cells.get("총액 / 이용금액"));
        assertEquals("계좌 적요",cells.get("적요 / 품목"));assertEquals("계좌 메모",cells.get("사용자 메모"));assertEquals("사용자 확인 완료",cells.get("사용 목적 입력 상태"));
        assertEquals("2026-12-09T00:00:00Z",cells.get("사용자 확인일시"));assertEquals("account.xlsx",cells.get("원본 파일"));
        assertEquals(50000L,source[6]);assertEquals(30000L,source[7]);
    }
    @Test void projectionReservesReceiptCellsWithoutReadingPastFinancialData(){
        var source=new Object[51];source[0]="2026-11-01";source[1]="법인카드";source[2]="가상거래처";source[3]=11000L;
        var members=new IdentityHashMap<Object[],String>();members.put(source,"card/row");
        var projected=ImportWorkbookLayout.project(Collections.singletonList(source),members);
        var row=projected.rows().get(0);
        assertEquals(53,row.length);assertEquals(11000L,row[5]);
        assertNull(row[16]);assertNull(row[17]);assertEquals("card/row",projected.members().get(row));
        assertEquals(51,source.length);assertEquals(11000L,source[3]);
        assertThrows(IllegalArgumentException.class,()->ImportWorkbookLayout.project(Collections.singletonList(new Object[50]),Map.of()));
    }
    private ImportAnalysis.Document document(String id,ImportFiles.Kind kind,ImportAnalysis.Transaction row){
        var file=new ImportFiles.Entry(id,kind,id+".xlsx",1,"application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",1,"2026-12-09T00:00:00Z","");
        return new ImportAnalysis.Document(file,new ImportAnalysis.Result(id,"READY","2026-12-09T00:00:00Z",List.of(row),List.of()));
    }
    @Test void defaultViewShowsThreeSheetsAndKeepsSourceAndComputedAmountsDistinct() throws Exception {
        var card=new ImportAnalysis.Transaction(1,2,"2026-11-01","12:00:00","가상문구","0000000015","사용","00123456","",11000L,null,1000L,null,null,null,"사무용품","KRW","","카드")
            .withCardAmountInput(new ImportCardAmounts.Input("","",false));
        var invoice=new ImportAnalysis.Transaction(1,2,"2026-11-02","","가상공급자","0000000015","매입","INV-001","",22000L,20000L,2000L,null,null,null,"용품","KRW","","세금계산서");
        var docs=List.of(document("card",ImportFiles.Kind.CARD_PDF,card),document("invoice",ImportFiles.Kind.TAX_INVOICE,invoice));
        try(var book=new XSSFWorkbook(new ByteArrayInputStream(ImportWorkbook.create(docs,"2026-11")))){
            assertEquals(9,book.getNumberOfSheets());assertEquals(0,book.getActiveSheetIndex());assertEquals(0,book.getFirstVisibleTab());
            for(int i=0;i<3;i++)assertEquals(List.of("통합내역","부가세 요약","검토내역").get(i),book.getSheetName(i));
            for(int i=0;i<book.getNumberOfSheets();i++)assertEquals(i<3?SheetVisibility.VISIBLE:SheetVisibility.HIDDEN,book.getSheetVisibility(i));
            var sheet=book.getSheet("통합내역");assertEquals(53,sheet.getRow(0).getLastCellNum());
            for(int i=0;i<53;i++)assertEquals(i>=ImportWorkbookLayout.MAIN_COLUMNS,sheet.isColumnHidden(i),"column "+i);
            assertTrue(sheet.getColumnOutlineLevel(ImportWorkbookLayout.MAIN_COLUMNS)>0);
            long previousMax=0;
            for(var columns:sheet.getCTWorksheet().getColsList())for(var col:columns.getColList()){
                assertTrue(col.getMin()>previousMax,"Column ranges must not overlap after serialization");
                assertEquals(col.getMin(),col.getMax());previousMax=col.getMax();
                if(col.getMin()>ImportWorkbookLayout.MAIN_COLUMNS&&col.getMin()<=53){assertTrue(col.getHidden());assertEquals(1,col.getOutlineLevel());}
                if(col.getMin()==54)assertTrue(col.getCollapsed(),"Excel expand marker must remain available");
            }
            assertEquals("거래 구분",sheet.getRow(0).getCell(2).getStringCellValue());
            assertEquals("가상문구",sheet.getRow(1).getCell(3).getStringCellValue());
            assertEquals(11000d,sheet.getRow(1).getCell(5).getNumericCellValue());
            assertEquals(10000d,sheet.getRow(1).getCell(8).getNumericCellValue());
            assertEquals(1000d,sheet.getRow(1).getCell(9).getNumericCellValue());
            assertEquals("차액 보완",sheet.getRow(1).getCell(10).getStringCellValue());
            int raw=ImportWorkbookLayout.column(sheet,"원본 공급가액");
            assertEquals("",sheet.getRow(1).getCell(raw).getStringCellValue());
            assertEquals(1000d,sheet.getRow(1).getCell(ImportWorkbookLayout.column(sheet,"원본 부가세")).getNumericCellValue());
            assertEquals(20000d,sheet.getRow(2).getCell(8).getNumericCellValue());
            assertEquals(2000d,sheet.getRow(2).getCell(9).getNumericCellValue());
            assertEquals("원본값 사용",sheet.getRow(2).getCell(10).getStringCellValue());
            assertEquals("00123456",sheet.getRow(1).getCell(ImportWorkbookLayout.column(sheet,"승인 / 문서번호")).getStringCellValue());
            assertEquals("card.xlsx",sheet.getRow(1).getCell(ImportWorkbookLayout.column(sheet,"원본 파일")).getStringCellValue());
            assertEquals(1,book.getSheet("카드내역").getLastRowNum());assertEquals(1,book.getSheet("세금계산서").getLastRowNum());
        }
        assertNull(card.supply());assertEquals(1000L,card.vat());assertEquals(11000L,card.amount());
    }
    @Test void emptyWorkbookStillOpensOnVisibleCombinedSheet() throws Exception {
        try(var book=new XSSFWorkbook(new ByteArrayInputStream(ImportWorkbook.create(List.of(),"2026-11")))){
            assertEquals("통합내역",book.getSheetAt(0).getSheetName());assertEquals(0,book.getSheetAt(0).getLastRowNum());
            assertEquals(SheetVisibility.VISIBLE,book.getSheetVisibility(0));
        }
    }
}
