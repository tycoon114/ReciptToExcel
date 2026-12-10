package kr.local.receipts;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;

class ImportReceiptLinksTest {
    @TempDir Path data;
    private final tools.jackson.databind.ObjectMapper json=JsonMapper.builder().build();
    private ImportReceiptLinks.Page page(String key,int page){return new ImportReceiptLinks.Page(key,"photo",page,"receipt.pdf","2026-10-16","12:49:53","식당",61000L,"61816147","원문","안내","2026-12-04T00:00:00Z",false);}
    private ImportReceiptLinks.Card card(String member,String approval){return new ImportReceiptLinks.Card(member,"2026-10-16","12:50:07","식당",61000L,approval,"card.xlsx","카드 2행","KRW");}
    @Test void uniqueDateAmountMatchesDespiteDifferentSecondsButConflictingApprovalDoesNot(){
        var matched=ImportReceiptLinks.match(List.of(page("p/1",1)),List.of(card("a","61816147")),Map.of(),json);
        assertEquals("AUTO",matched.receipts().get(0).status());assertEquals("a",matched.receipts().get(0).member());
        matched=ImportReceiptLinks.match(List.of(page("p/1",1)),List.of(card("a","OTHER")),Map.of(),json);
        assertEquals("REVIEW",matched.receipts().get(0).status());assertTrue(matched.receipts().get(0).member().isBlank());
    }
    @Test void ambiguousTransactionsRequireChoiceAndManualUnlinkDoesNotAutoAttachAgain(){
        var pages=List.of(page("p/1",1));var cards=List.of(card("a","61816147"),card("b","61816147"));
        var result=ImportReceiptLinks.match(pages,cards,Map.of(),json);
        assertEquals("REVIEW",result.receipts().get(0).status());assertEquals(2,result.receipts().get(0).candidates().size());
        var linked=Map.of("p/1",new ImportReceiptLinks.Decision("b","LINK","now"));
        assertEquals("b",ImportReceiptLinks.match(pages,cards,linked,json).receipts().get(0).member());
        var unlinked=Map.of("p/1",new ImportReceiptLinks.Decision("","NONE","now"));
        assertEquals("UNLINKED",ImportReceiptLinks.match(pages,List.of(cards.get(0)),unlinked,json).receipts().get(0).status());
    }
    @Test void rememberedAutomaticTargetIsNotSilentlyMovedToAReplacementRow(){
        var saved=Map.of("p/1",new ImportReceiptLinks.Decision("old","AUTO_LINK","now"));
        var result=ImportReceiptLinks.match(List.of(page("p/1",1)),List.of(card("new","61816147")),saved,json);
        assertEquals("STALE",result.receipts().get(0).status());assertTrue(result.receipts().get(0).member().isBlank());
    }
    @Test void approvalDateWinsOverPrintedSaleDate(){
        assertEquals(Set.of("2026-10-17"),ImportReceiptLinks.approvalDate("판매시간 20261016 23:59:58\n승 인 일 시 2026-10-17 00:00:02"));
        assertTrue(ImportReceiptLinks.approvalDate("판매시간 20261016").isEmpty());
    }
    private ImportAnalysis.Transaction row(int line,String date,long amount){
        return new ImportAnalysis.Transaction(1,line,date,"12:00:00","식당","","사용","","",amount,null,null,null,null,null,"","KRW","","카드");
    }
    private ImportAnalysis.Document document(List<ImportAnalysis.Transaction> rows){
        var file=new ImportFiles.Entry("card",ImportFiles.Kind.CARD_PDF,"card.xlsx",0,"application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",0,"now","");
        return new ImportAnalysis.Document(file,new ImportAnalysis.Result("card","READY","now",rows,List.of()));
    }
    private byte[] png()throws Exception{
        var out=new ByteArrayOutputStream();javax.imageio.ImageIO.write(new java.awt.image.BufferedImage(20,40,java.awt.image.BufferedImage.TYPE_INT_RGB),"png",out);return out.toByteArray();
    }
    @Test void exportPicturesFollowStableMembersAfterDateSortingAndExistingSheetsStay() throws Exception {
        var later=row(2,"2026-10-17",61000);var earlier=row(3,"2026-10-16",11000);var doc=document(List.of(later,earlier));
        var pictures=Map.of(
                ImportReceiptLinks.member(doc,later),List.of(new ImportReceiptLinks.Picture("p/2","receipt.pdf 2쪽",png())),
                ImportReceiptLinks.member(doc,earlier),List.of(new ImportReceiptLinks.Picture("p/1","receipt.pdf 1쪽",png())));
        try(var book=new XSSFWorkbook(new ByteArrayInputStream(ImportWorkbook.create(List.of(doc),"2026-10",pictures)))){
            assertEquals(9, book.getNumberOfSheets());assertNotNull(book.getSheet("처리현황"));assertNotNull(book.getSheet("검토내역"));
            var sheet=book.getSheet("통합내역");assertEquals("2026-10-16",sheet.getRow(1).getCell(ImportWorkbookLayout.column(sheet,"거래일 / 작성일")).getStringCellValue());
            assertEquals("2026-10-17",sheet.getRow(3).getCell(ImportWorkbookLayout.column(sheet,"거래일 / 작성일")).getStringCellValue());
            assertEquals(11000d,sheet.getRow(1).getCell(ImportWorkbookLayout.column(sheet,"총액 / 이용금액")).getNumericCellValue());assertEquals(61000d,sheet.getRow(3).getCell(ImportWorkbookLayout.column(sheet,"총액 / 이용금액")).getNumericCellValue());
            assertEquals(2,book.getAllPictures().size());assertEquals(4,sheet.getLastRowNum());
            assertFalse(sheet.getRowSumsBelow());
            // Column folding and receipt-row folding must coexist after serialization.
            assertFalse(sheet.isColumnHidden(ImportWorkbookLayout.column(sheet,"영수증 사진")));
            assertFalse(sheet.isColumnHidden(ImportWorkbookLayout.column(sheet,"연결 영수증")));
            for(int col=ImportWorkbookLayout.MAIN_COLUMNS;col<53;col++)assertTrue(sheet.isColumnHidden(col),"detail column "+col);
            assertTrue(sheet.getCTWorksheet().getSheetPr().getOutlinePr().getSummaryRight());
            for(int detail:List.of(2,4)) {
                assertTrue(sheet.getRow(detail).getZeroHeight());
                assertEquals(1,sheet.getRow(detail).getOutlineLevel());
                assertTrue(sheet.getRow(detail).getCell(ImportWorkbookLayout.column(sheet,"총액 / 이용금액")).getStringCellValue().isBlank());
                assertTrue(sheet.getRow(detail-1).getCTRow().getCollapsed());
                assertFalse(sheet.getRow(detail-1).getZeroHeight());
            }
            var picture=(org.apache.poi.xssf.usermodel.XSSFPicture)sheet.getDrawingPatriarch().getShapes().get(0);
            assertEquals(2,picture.getClientAnchor().getRow1());assertEquals(ImportWorkbookLayout.column(sheet,"영수증 사진"),picture.getClientAnchor().getCol1());
            assertEquals(org.apache.poi.ss.usermodel.ClientAnchor.AnchorType.MOVE_AND_RESIZE,picture.getClientAnchor().getAnchorType());
            var second=(org.apache.poi.xssf.usermodel.XSSFPicture)sheet.getDrawingPatriarch().getShapes().get(1);
            assertEquals(4,second.getClientAnchor().getRow1());
            assertEquals("receipt.pdf 1쪽",sheet.getRow(2).getCell(ImportWorkbookLayout.column(sheet,"연결 영수증")).getStringCellValue());
            assertEquals("receipt.pdf 2쪽",sheet.getRow(4).getCell(ImportWorkbookLayout.column(sheet,"연결 영수증")).getStringCellValue());
        }
        try(var book=new XSSFWorkbook(new ByteArrayInputStream(ImportWorkbook.create(List.of(doc),"2026-11",pictures)))){
            assertTrue(book.getAllPictures().isEmpty());assertEquals(0,book.getSheet("통합내역").getLastRowNum());
        }
    }
    @Test void ocrFailurePreservesPreviouslyReadPagesAndDecisions()throws Exception{
        var files=new ImportFiles(json,data.toString());var analysis=new ImportAnalysis(files,json,data.toString());
        byte[] pdf;
        try(var doc=new org.apache.pdfbox.pdmodel.PDDocument();var out=new ByteArrayOutputStream()){
            doc.addPage(new org.apache.pdfbox.pdmodel.PDPage());doc.save(out);pdf=out.toByteArray();
        }
        var uploaded=files.upload(ImportFiles.Kind.RECEIPT_PHOTO,new MockMultipartFile("file","receipt.pdf","application/pdf",pdf));
        boolean[] fail={false};
        var reader=new ReceiptAnalyzer(null,json,false,"http://localhost:11434","test"){
            @Override public Analysis analyzeWithWindows(Path path,String hint){
                if(fail[0])throw ReceiptService.bad("Paddle worker failed");
                return fromText("합계 61,000\n2026-10-16",hint,EvidenceKind.RECEIPT);
            }
        };
        var links=new ImportReceiptLinks(files,analysis,reader,json,data.toString());
        var first=links.analyze(uploaded.id());
        var saved=links.decide(new ImportReceiptLinks.Request(first.receipts().get(0).receipt().key(),"","NONE",first.version()));
        fail[0]=true;
        assertThrows(ResponseStatusException.class,()->links.analyze(uploaded.id()));
        var remaining=links.list();assertEquals(saved.receipts(),remaining.receipts());assertEquals(saved.version(),remaining.version());
    }
    @Test void receiptPdfIsAcceptedPageByPageAndManualDecisionsSurviveRestart()throws Exception{
        var files=new ImportFiles(json,data.toString());var analysis=new ImportAnalysis(files,json,data.toString());
        byte[] pdf;
        try(var doc=new org.apache.pdfbox.pdmodel.PDDocument();var out=new ByteArrayOutputStream()){
            doc.addPage(new org.apache.pdfbox.pdmodel.PDPage());doc.addPage(new org.apache.pdfbox.pdmodel.PDPage());doc.save(out);pdf=out.toByteArray();
        }
        var uploaded=files.upload(ImportFiles.Kind.RECEIPT_PHOTO,new MockMultipartFile("file","scan.pdf","application/pdf",pdf));
        assertFalse(ImportAnalysis.analyzable(uploaded));assertEquals(2,uploaded.pages());
        var reader=new ReceiptAnalyzer(null,json,false,"http://localhost:11434","test"){
            @Override public Analysis analyzeWithWindows(Path path,String hint){return fromText("합계 61,000\n2026-10-16",hint,EvidenceKind.RECEIPT);}
        };
        var links=new ImportReceiptLinks(files,analysis,reader,json,data.toString());
        var read=links.analyze(uploaded.id());assertEquals(2,read.receipts().size());
        assertTrue(links.image(uploaded.id(),2).length>0);
        var first=read.receipts().get(0).receipt().key();
        var after=links.decide(new ImportReceiptLinks.Request(first,"","NONE",read.version()));
        assertEquals("UNLINKED",after.receipts().get(0).status());
        var restarted=new ImportReceiptLinks(files,analysis,reader,json,data.toString());
        assertEquals("UNLINKED",restarted.list().receipts().get(0).status());
        assertThrows(ResponseStatusException.class,()->restarted.decide(new ImportReceiptLinks.Request(first,"","AUTO",read.version())));
        analysis.delete(uploaded.id());links.removeReceipt(uploaded.id());assertTrue(links.list().receipts().isEmpty());
    }
}
