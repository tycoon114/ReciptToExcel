package kr.local.receipts;

import java.io.*;
import java.nio.file.*;
import java.time.LocalDate;
import java.util.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockMultipartFile;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;

class ImportInvoiceVatTest {
    private static int column(org.apache.poi.ss.usermodel.Sheet sheet,String name){
        for(var cell:sheet.getRow(0))if(name.equals(cell.toString()))return cell.getColumnIndex();
        throw new AssertionError(name);
    }
    @TempDir Path data;
    private final tools.jackson.databind.ObjectMapper json=JsonMapper.builder().build();
    private final LocalDate today=LocalDate.of(2026,12,4);
    private ImportAnalysis.Transaction row(String type,Long amount,Long supply,Long vat) {
        return new ImportAnalysis.Transaction(1,2,"2026-11-01","","가상공급처","000-00-00015",type,"202611010000000000000001","",amount,supply,vat,null,null,null,"사무용품 구매","KRW","","샘플");
    }
    private ImportAnnotations.Value value(String purpose,String relation){return new ImportAnnotations.Value(purpose,relation,"","now","revision",null);}
    @Test void purposeAndBusinessRelationDetermineCandidatesWithoutChangingAmounts() {
        var row=row("매입",110000L,100000L,10000L);
        assertEquals("REVIEW",ImportInvoiceVat.evaluate(row,null,today).code());
        assertEquals(10000L,ImportInvoiceVat.evaluate(row,value("사무용품","업무용"),today).candidateVat());
        assertEquals(0L,ImportInvoiceVat.evaluate(row,value("거래처 식사·접대","업무용"),today).candidateVat());
        assertEquals(0L,ImportInvoiceVat.evaluate(row,value("사무용품","개인용"),today).candidateVat());
        for(String relation:List.of("미확인","혼합"))assertNull(ImportInvoiceVat.evaluate(row,value("사무용품",relation),today).candidateVat());
        assertEquals("VEHICLE",ImportInvoiceVat.evaluate(row,value("차량 관련","업무용"),today).rule());
        assertEquals("PURPOSE",ImportInvoiceVat.evaluate(row,value("기타","업무용"),today).rule());
        assertEquals(10000L,row.vat());assertEquals(110000L,row.amount());
    }
    @Test void salesMissingTaxMismatchAndCorrectionNeverBecomePurchaseCandidates() {
        var input=value("사무용품","업무용");
        assertEquals("NOT_PURCHASE",ImportInvoiceVat.evaluate(row("매출",110000L,100000L,10000L),input,today).code());
        assertEquals("DIRECTION",ImportInvoiceVat.evaluate(row("미지정",110000L,100000L,10000L),input,today).rule());
        assertEquals("AMOUNTS",ImportInvoiceVat.evaluate(row("매입",110000L,100000L,null),input,today).rule());
        assertEquals("AMOUNTS",ImportInvoiceVat.evaluate(row("매입",110001L,100000L,10000L),input,today).rule());
        assertEquals("CORRECTION",ImportInvoiceVat.evaluate(row("매입",-110000L,-100000L,-10000L),input,today).rule());
        assertEquals("NO_VAT",ImportInvoiceVat.evaluate(row("매입",100000L,100000L,0L),null,today).code());
    }
    private ImportAnnotations.Request edit(ImportAnalysis.Document doc,String purpose,String relation) {
        var row=doc.analysis().rows().get(0);var before=doc.annotations().get(row.annotationKey());
        return new ImportAnnotations.Request("2026-11",List.of(new ImportAnnotations.Edit(doc.file().id(),row.annotationKey(),before==null?"":before.revision(),purpose,relation,"")));
    }
    private double summary(XSSFWorkbook book,String label) {
        for(var row:book.getSheet("부가세 요약"))if(label.equals(row.getCell(0).getStringCellValue()))return row.getCell(1).getNumericCellValue();
        throw new AssertionError(label);
    }
    @Test void savingReevaluatesInvoicesImmediatelyPersistsAndExportsSeparateSubtotal() throws Exception {
        var files=new ImportFiles(json,data.toString());var service=new ImportAnalysis(files,json,data.toString());byte[] bytes;
        try(var book=new XSSFWorkbook();var out=new ByteArrayOutputStream()) {
            var sheet=book.createSheet("샘플");String[] headers={"작성일자","매출·매입","공급자상호","공급자사업자등록번호","공급가액","부가세","합계금액","문서번호","품목"};
            var header=sheet.createRow(0);for(int i=0;i<headers.length;i++)header.createCell(i).setCellValue(headers[i]);
            Object[] fields={"2026-11-01","매입","가상공급처","000-00-00015",100000,10000,110000,"202611010000000000000001","사무용품 구매"};
            var row=sheet.createRow(1);for(int i=0;i<fields.length;i++){var cell=row.createCell(i);if(fields[i]instanceof Number n)cell.setCellValue(n.doubleValue());else cell.setCellValue(fields[i].toString());}
            book.write(out);bytes=out.toByteArray();
        }
        var file=files.upload(ImportFiles.Kind.TAX_INVOICE,new MockMultipartFile("file","invoice.xlsx","application/octet-stream",bytes));service.analyze(file.id());
        var before=service.list().get(0);assertEquals("REVIEW",before.invoiceReviews().values().iterator().next().code());
        var after=service.saveAnnotations(edit(before,"사무용품","업무용")).get(0);
        assertEquals(10000L,after.invoiceReviews().values().iterator().next().candidateVat());assertEquals(before.analysis().rows(),after.analysis().rows());
        assertArrayEquals(bytes,Files.readAllBytes(files.original(file.id())));
        assertEquals(10000L,new ImportAnalysis(files,json,data.toString()).list().get(0).invoiceReviews().values().iterator().next().candidateVat());
        assertEquals("CANDIDATE",json.readTree(json.writeValueAsString(after)).path("invoiceReviews").path(after.analysis().rows().get(0).annotationKey()).path("code").asText());
        try(var book=new XSSFWorkbook(new ByteArrayInputStream(ImportWorkbook.create(service.list(),"2026-11")))) {
            assertEquals(9, book.getNumberOfSheets());
            assertEquals(10000d,summary(book,"매입 세금계산서 공제 후보 소계 (원)"));
            assertEquals(10000d,book.getSheet("통합내역").getRow(1).getCell(ImportWorkbookLayout.column(book.getSheet("통합내역"),"공제 후보 세액")).getNumericCellValue());
            assertEquals(10000d,book.getSheet("세금계산서").getRow(1).getCell(column(book.getSheet("세금계산서"),"공제 후보 세액")).getNumericCellValue());
            assertTrue(book.getSheet("카드내역").getLastRowNum()==0);
        }
        after=service.saveAnnotations(edit(after,"거래처 식사·접대","업무용")).get(0);
        assertEquals("NON_DEDUCTIBLE",after.invoiceReviews().values().iterator().next().code());
        assertEquals(0L,after.invoiceReviews().values().iterator().next().candidateVat());
        after=service.saveAnnotations(edit(after,"사무용품","혼합")).get(0);
        assertEquals("REVIEW",after.invoiceReviews().values().iterator().next().code());assertNull(after.invoiceReviews().values().iterator().next().candidateVat());
    }
    @Test void duplicateHeldInvoiceIsExcludedFromReviewCandidates() {
        var row=row("매입",110000L,100000L,10000L);
        var file=new ImportFiles.Entry("test",ImportFiles.Kind.TAX_INVOICE,"test.xlsx",0,"test",0,"","");
        var doc=new ImportAnalysis.Document(file,new ImportAnalysis.Result("test","READY","",List.of(row),List.of()),Map.of(row.annotationKey(),value("사무용품","업무용")),
                Map.of(row.annotationKey(),new ImportTransactionDuplicates.Review("PENDING","보류",false,"g","other/x","v","","")));
        assertEquals("EXCLUDED",doc.invoiceReviews().get(row.annotationKey()).code());assertNull(doc.invoiceReviews().get(row.annotationKey()).candidateVat());
    }
    @Test void positiveCorrectionReasonAlsoRequiresReview() {
        var parsed=ImportPdfParser.invoiceFields(Map.of("작성일자","2026-11-01","공급자상호","가상공급처",
                "공급자사업자번호","000-00-00015","문서번호","202611010000000000000001",
                "공급가액","100000","부가세","10000","합계금액","110000","수정사유","공급가액변동"),1,"매입");
        var review=ImportInvoiceVat.evaluate(parsed.rows().get(0),value("사무용품","업무용"),today);
        assertEquals("REVIEW",review.code());assertNull(review.candidateVat());
    }
}
