package kr.local.receipts;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/imports")
public class ImportController {
    private final ImportFiles files;
    private final ImportAnalysis analysis;
    private ImportCardVat cardVat;
    private ImportReceiptLinks receiptLinks;
    @org.springframework.beans.factory.annotation.Autowired
    public void receiptLinks(ImportReceiptLinks receiptLinks) { this.receiptLinks=receiptLinks; }
    @GetMapping("/receipt-links") public ImportReceiptLinks.View receiptLinks() throws IOException { return receiptLinks.list(); }
    @PostMapping("/receipt-links") public ImportReceiptLinks.View receiptDecision(@RequestBody ImportReceiptLinks.Request request) throws IOException { return receiptLinks.decide(request); }
    @PostMapping("/receipt-links/{id}/analyze") public ImportReceiptLinks.View receiptAnalyze(@PathVariable String id) throws IOException { return receiptLinks.analyze(id); }
    @GetMapping("/receipt-links/{id}/{page}/image") public ResponseEntity<byte[]> receiptImage(@PathVariable String id,@PathVariable int page) throws IOException {
        return ResponseEntity.ok().contentType(MediaType.IMAGE_PNG).cacheControl(CacheControl.noStore()).body(receiptLinks.image(id,page));
    }
    public ImportController(ImportFiles files, ImportAnalysis analysis) { this.files = files; this.analysis = analysis; }
    @org.springframework.beans.factory.annotation.Autowired
    public ImportController(ImportFiles files, ImportAnalysis analysis, ImportCardVat cardVat) {
        this(files, analysis); this.cardVat = cardVat;
    }
    @GetMapping public List<ImportFiles.Entry> list() throws IOException { return files.list(); }
    @PostMapping public ImportFiles.Entry upload(@RequestParam("kind") ImportFiles.Kind kind,
            @RequestParam("file") MultipartFile file,
            @RequestParam(defaultValue = "") String invoiceDirection) throws IOException { return files.upload(kind, file, invoiceDirection); }
    @DeleteMapping("/{id}") public ResponseEntity<Void> delete(@PathVariable String id) throws IOException {
        analysis.delete(id);
        if(receiptLinks!=null)receiptLinks.removeReceipt(id);
        return ResponseEntity.noContent().build();
    }
    @GetMapping("/analysis") public List<ImportAnalysis.Document> analysis() throws IOException { return analysis.list(); }
    @PostMapping("/file-currency") public List<ImportAnalysis.Document> fileCurrency(
            @RequestBody ImportFileCurrencies.Request request) throws IOException {
        return analysis.saveFileCurrency(request);
    }
    @PostMapping("/vat-duplicates") public List<ImportAnalysis.Document> vatDuplicateDecision(
            @RequestBody ImportVatDuplicates.Request request) throws IOException {
        return analysis.saveVatDuplicateDecision(request);
    }
    @PostMapping("/card-cancellations") public List<ImportAnalysis.Document> cancellationDecision(
            @RequestBody ImportCardCancellations.Request request) throws IOException {
        return analysis.saveCancellationDecision(request);
    }
    @PostMapping("/transaction-duplicates") public List<ImportAnalysis.Document> duplicateDecision(
            @RequestBody ImportTransactionDuplicates.Request request) throws IOException {
        return analysis.saveDuplicateDecision(request);
    }
    @PostMapping("/annotations") public List<ImportAnalysis.Document> annotations(@RequestBody ImportAnnotations.Request request) throws IOException {
        return analysis.saveAnnotations(request);
    }
    @PostMapping("/card-vat") public List<ImportAnalysis.Document> cardVat(@RequestParam(defaultValue = "LIVE") String mode) throws IOException {
        return cardVat.review(mode);
    }
    @PostMapping("/card-vat/test-month") public List<ImportAnalysis.Document> generateTestMonth(@RequestParam String month) throws IOException {
        return cardVat.generateTestMonth(month);
    }
    @PostMapping("/card-vat/clear-test") public List<ImportAnalysis.Document> clearTestReviews() throws IOException {
        return cardVat.clearTestReviews();
    }
    @PostMapping("/{id}/analyze") public ImportAnalysis.Result analyze(@PathVariable String id) throws IOException { return analysis.analyze(id); }
    @GetMapping("/export.xlsx") public ResponseEntity<byte[]> export(@RequestParam(required = false) String month) throws IOException {
        String selected = ImportAnalysis.month(month);
        var documents = analysis.list();
        if (!selected.isEmpty() && !ImportWorkbook.hasTransactions(documents, selected))
            throw ReceiptService.bad("선택한 월의 내역이 0건이라 엑셀을 만들 수 없습니다.");
        return ResponseEntity.ok().contentType(MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                        .filename("추출내역_" + (selected.isEmpty() ? "전체" : selected) + ".xlsx", StandardCharsets.UTF_8).build().toString())
                .body(ImportWorkbook.create(documents, selected, receiptLinks==null?java.util.Map.of():receiptLinks.pictures(documents,selected)));
    }
    @GetMapping("/{id}/original") public ResponseEntity<FileSystemResource> original(@PathVariable String id) throws IOException {
        var entry = files.get(id);
        return ResponseEntity.ok().contentType(MediaType.parseMediaType(entry.mediaType()))
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                        .filename(entry.name(), StandardCharsets.UTF_8).build().toString())
                .body(new FileSystemResource(files.original(id)));
    }
}
