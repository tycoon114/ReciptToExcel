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

class ImportFileCurrenciesTest {
    @TempDir Path data;
    private final tools.jackson.databind.ObjectMapper json=JsonMapper.builder().build();
    private ImportFiles.Entry upload(ImportFiles files,String currency,boolean tax) throws Exception {
        byte[] bytes;
        try(var book=new XSSFWorkbook();var out=new ByteArrayOutputStream()){
            var sheet=book.createSheet("통화검토");
            String[] headers={"사용일자","가맹점명","사업자번호","승인번호","이용금액","공급가액","부가세","통화","적요"};
            var head=sheet.createRow(0);for(int i=0;i<headers.length;i++)head.createCell(i).setCellValue(headers[i]);
            var row=sheet.createRow(1);String[] values={"2026-11-03","가상상점","000-00-00029","00001234","110000",tax?"100000":"",tax?"10000":"",currency,"사무용품"};
            for(int i=0;i<values.length;i++)row.createCell(i).setCellValue(values[i]);
            book.write(out);bytes=out.toByteArray();
        }
        return files.upload(ImportFiles.Kind.CARD_PDF,new MockMultipartFile("file","currency.xlsx","application/octet-stream",bytes));
    }
    private ImportAnalysis.Document find(List<ImportAnalysis.Document> docs,String id){return docs.stream().filter(x->x.file().id().equals(id)).findFirst().orElseThrow();}
    private ImportAnalysis.Document seed(ImportAnalysis service,ImportFiles.Entry file) throws Exception {
        service.analyze(file.id());var doc=find(service.list(),file.id());var row=doc.analysis().rows().get(0);
        var lookup=new NtsBusinessLookup.Result("0000000029","FOUND","01","계속사업자","01","부가가치세 일반과세자","","","","","2026-12-09T00:00:00Z");
        var review=ImportCardVat.evaluate(row,lookup,"",null);
        service.saveCardReviews(doc.analysis(),List.of(new ImportAnalysis.CardReview(row.page(),row.line(),row.sheet(),"0000000029","TEST",lookup,review,null,"now","")));
        return find(service.saveAnnotations(new ImportAnnotations.Request("2026-11",List.of(new ImportAnnotations.Edit(file.id(),row.annotationKey(),"","사무용품","업무용","")))),file.id());
    }
    @Test void currencyIsSupplementalReevaluatesCachedLookupAndPreservesSourceIdentityAndExport() throws Exception {
        var files=new ImportFiles(json,data.toString());var service=new ImportAnalysis(files,json,data.toString());var file=upload(files,"",true);var before=seed(service,file);
        var rawPath=data.resolve("import-analysis").resolve(file.id()+".json");String raw=Files.readString(rawPath);
        byte[] original=Files.readAllBytes(files.original(file.id()));String key=before.analysis().rows().get(0).annotationKey();
        var after=find(service.saveFileCurrency(new ImportFileCurrencies.Request(file.id(),"KRW","")),file.id());
        var row=after.analysis().rows().get(0);
        assertEquals("KRW",row.currency());assertEquals("",row.sourceCurrency());assertEquals(key,row.annotationKey());
        assertEquals("사무용품",after.annotations().get(key).purpose());assertEquals("KRW",after.currencySetting().currency());
        assertEquals("CANDIDATE",after.analysis().cardReviews().get(0).review().code());assertEquals(10000L,after.analysis().cardReviews().get(0).candidateVat());
        assertEquals(before.analysis().cardReviews().get(0).lookup(),after.analysis().cardReviews().get(0).lookup());
        assertEquals("READY",after.analysis().status());assertTrue(after.analysis().issues().isEmpty());assertEquals("",row.warning());
        assertEquals(raw,Files.readString(rawPath));assertArrayEquals(original,Files.readAllBytes(files.original(file.id())));
        var reloaded=find(new ImportAnalysis(files,json,data.toString()).list(),file.id());assertEquals("KRW",reloaded.analysis().rows().get(0).currency());assertEquals(key,reloaded.analysis().rows().get(0).annotationKey());
        try(var book=new XSSFWorkbook(new ByteArrayInputStream(ImportWorkbook.create(List.of(after),"2026-11")))){
            var sheet=book.getSheet("통합내역");int column=-1;
            for(var cell:sheet.getRow(0))if("통화".equals(cell.getStringCellValue()))column=cell.getColumnIndex();
            assertTrue(column>=0);assertEquals("KRW",sheet.getRow(1).getCell(column).getStringCellValue());
            assertTrue(book.getSheet("처리현황").getRow(1).getCell(8).getStringCellValue().contains("KRW"));
        }
        // Fresh lookups can still be saved against the effective view without overwriting source rows.
        service.saveCardReviews(after.analysis(),after.analysis().cardReviews());
        var stored=json.readValue(Files.readString(rawPath),ImportAnalysis.Result.class);assertEquals("",stored.rows().get(0).currency());assertNull(stored.rows().get(0).sourceCurrency());
        service.clearTestReviews();stored=json.readValue(Files.readString(rawPath),ImportAnalysis.Result.class);assertEquals("",stored.rows().get(0).currency());
    }
    @Test void missingVatRemainsMissingAndRevertingCurrencyRestoresOnlyCurrencyWarnings() throws Exception {
        var files=new ImportFiles(json,data.toString());var service=new ImportAnalysis(files,json,data.toString());var file=upload(files,"",false);var before=seed(service,file);
        var after=find(service.saveFileCurrency(new ImportFileCurrencies.Request(file.id(),"KRW","")),file.id());var row=after.analysis().rows().get(0);
        assertNull(row.vat());assertNull(row.supply());assertNotEquals("CANDIDATE",after.analysis().cardReviews().get(0).review().code());
        assertFalse(after.analysis().cardReviews().get(0).review().reason().contains("통화가 원화"));
        String revision=after.currencySetting().revision();
        assertThrows(ResponseStatusException.class,()->service.saveFileCurrency(new ImportFileCurrencies.Request(file.id(),"KRW","")));
        after=find(service.saveFileCurrency(new ImportFileCurrencies.Request(file.id(),"",revision)),file.id());
        assertEquals("",after.analysis().rows().get(0).currency());assertEquals(before.analysis().rows().get(0).annotationKey(),after.analysis().rows().get(0).annotationKey());
        assertEquals("REVIEW",after.analysis().status());assertTrue(after.analysis().rows().get(0).warning().contains("통화 미확인"));
    }
    @Test void settingBeforeAnalysisSurvivesAnalysisAndExplicitForeignCurrencyIsNotReinterpreted() throws Exception {
        var files=new ImportFiles(json,data.toString());var service=new ImportAnalysis(files,json,data.toString());var file=upload(files,"",false);
        service.saveFileCurrency(new ImportFileCurrencies.Request(file.id(),"KRW",""));service.analyze(file.id());
        assertEquals("KRW",find(service.list(),file.id()).analysis().rows().get(0).currency());
        var foreign=upload(files,"USD",true);service.analyze(foreign.id());
        assertThrows(ResponseStatusException.class,()->service.saveFileCurrency(new ImportFileCurrencies.Request(foreign.id(),"KRW","")));
        assertEquals("USD",find(service.list(),foreign.id()).analysis().rows().get(0).currency());
        service.delete(file.id());assertFalse(new ImportFileCurrencies(json,data.toString()).read().values().containsKey(file.id()));
    }
}
