package kr.local.receipts;

import java.io.IOException;
import java.nio.file.*;
import java.time.Instant;
import java.time.YearMonth;
import java.util.*;
import org.apache.pdfbox.Loader;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

/** 등록 파일별 분석 결과를 원자적으로 교체합니다. 재분석 시 이전 행을 누적하지 않습니다. */
@Service
public class ImportAnalysis {
    public record Transaction(int page, int line, String date, String time, String party,
            String businessNumber, String type, String reference, String originalReference,
            Long amount, Long supply, Long vat, Long deposit, Long withdrawal, Long balance,
            String description, String currency, String warning, String sheet, String sourceCurrency, ImportCardAmounts.Input cardAmountInput) {
        public Transaction(int page,int line,String date,String time,String party,String businessNumber,String type,String reference,String originalReference,
                Long amount,Long supply,Long vat,Long deposit,Long withdrawal,Long balance,String description,String currency,String warning,String sheet,String sourceCurrency){
            this(page,line,date,time,party,businessNumber,type,reference,originalReference,amount,supply,vat,deposit,withdrawal,balance,description,currency,warning,sheet,sourceCurrency,null);
        }
        @com.fasterxml.jackson.annotation.JsonProperty(value="amountCompletion",access=com.fasterxml.jackson.annotation.JsonProperty.Access.READ_ONLY)
        public ImportCardAmounts.Result amountCompletion(){return ImportCardAmounts.evaluate(this);}
        @com.fasterxml.jackson.annotation.JsonProperty(value="effectiveSupply",access=com.fasterxml.jackson.annotation.JsonProperty.Access.READ_ONLY)
        public Long effectiveSupply(){return amountCompletion().supply();}
        @com.fasterxml.jackson.annotation.JsonProperty(value="effectiveVat",access=com.fasterxml.jackson.annotation.JsonProperty.Access.READ_ONLY)
        public Long effectiveVat(){return amountCompletion().vat();}
        Transaction withCardAmountInput(ImportCardAmounts.Input input){
            return new Transaction(page,line,date,time,party,businessNumber,type,reference,originalReference,amount,supply,vat,deposit,withdrawal,balance,description,currency,warning,sheet,sourceCurrency,input);
        }
        public Transaction(int page, int line, String date, String time, String party, String businessNumber,
                String type, String reference, String originalReference, Long amount, Long supply, Long vat,
                Long deposit, Long withdrawal, Long balance, String description, String currency, String warning, String sheet) {
            this(page,line,date,time,party,businessNumber,type,reference,originalReference,amount,supply,vat,
                    deposit,withdrawal,balance,description,currency,warning,sheet,null);
        }
        public Transaction(int page, int line, String date, String time, String party, String businessNumber,
                String type, String reference, String originalReference, Long amount, Long supply, Long vat,
                Long deposit, Long withdrawal, Long balance, String description, String currency, String warning) {
            this(page, line, date, time, party, businessNumber, type, reference, originalReference, amount, supply, vat,
                    deposit, withdrawal, balance, description, currency, warning, "");
        }
        @com.fasterxml.jackson.annotation.JsonProperty(value = "amountValidation", access = com.fasterxml.jackson.annotation.JsonProperty.Access.READ_ONLY)
        public ImportAmountValidation.Result amountValidation() { return ImportAmountValidation.evaluate(this); }

        @com.fasterxml.jackson.annotation.JsonProperty(value = "annotationKey", access = com.fasterxml.jackson.annotation.JsonProperty.Access.READ_ONLY)
        public String annotationKey() { return ImportAnnotations.fingerprint(this); }

        Transaction inSheet(String name) {
            return new Transaction(page, line, date, time, party, businessNumber, type, reference, originalReference,
                    amount, supply, vat, deposit, withdrawal, balance, description, currency, warning, name, sourceCurrency, cardAmountInput);
        }
    }
    public record Issue(int page, String message, String sheet) {
        public Issue(int page, String message) { this(page, message, ""); }
    }
    public record Result(String id, String status, String analyzedAt,
            List<Transaction> rows, List<Issue> issues, List<CardReview> cardReviews) {
        public Result { cardReviews = cardReviews == null ? List.of() : List.copyOf(cardReviews); }
        public Result(String id, String status, String analyzedAt, List<Transaction> rows, List<Issue> issues) {
            this(id, status, analyzedAt, rows, issues, List.of());
        }
    }
    public record CardReview(int page, int line, String sheet, String businessNumber, String mode,
            NtsBusinessLookup.Result lookup, VatDeductionReview.Result review, Long candidateVat,
            String checkedAt, String lookupError) {
        @com.fasterxml.jackson.annotation.JsonProperty(value = "displayReason", access = com.fasterxml.jackson.annotation.JsonProperty.Access.READ_ONLY)
        public String displayReason() { return VatDeductionReview.displayReason(review); }
    }
    public record Document(ImportFiles.Entry file, Result analysis, Map<String, ImportAnnotations.Value> annotations,
            Map<String, ImportTransactionDuplicates.Review> duplicateReviews,
            Map<String, ImportCardCancellations.Review> cancellationReviews,
            Map<String, ImportVatDuplicates.Review> vatDuplicateReviews, ImportFileCurrencies.Value currencySetting) {
        public Document {
            annotations = annotations == null ? Map.of() : Map.copyOf(annotations);
            duplicateReviews = duplicateReviews == null ? Map.of() : Map.copyOf(duplicateReviews);
            cancellationReviews = cancellationReviews == null ? Map.of() : Map.copyOf(cancellationReviews);
            vatDuplicateReviews = vatDuplicateReviews == null ? Map.of() : Map.copyOf(vatDuplicateReviews);
        }
        @com.fasterxml.jackson.annotation.JsonProperty(value="invoiceReviews",access=com.fasterxml.jackson.annotation.JsonProperty.Access.READ_ONLY)
        public Map<String,ImportInvoiceVat.Review> invoiceReviews() {
            if(file.kind()!=ImportFiles.Kind.TAX_INVOICE)return Map.of();
            var values=new LinkedHashMap<String,ImportInvoiceVat.Review>();
            for(var row:analysis.rows())values.put(row.annotationKey(),ImportInvoiceVat.evaluate(this,row));
            return values;
        }
        public Document(ImportFiles.Entry file, Result analysis, Map<String,ImportAnnotations.Value> annotations,
                Map<String,ImportTransactionDuplicates.Review> duplicateReviews,Map<String,ImportCardCancellations.Review> cancellationReviews,
                Map<String,ImportVatDuplicates.Review> vatDuplicateReviews) {
            this(file,analysis,annotations,duplicateReviews,cancellationReviews,vatDuplicateReviews,null);
        }
        public Document(ImportFiles.Entry file, Result analysis, Map<String,ImportAnnotations.Value> annotations,
                Map<String,ImportTransactionDuplicates.Review> duplicateReviews, Map<String,ImportCardCancellations.Review> cancellationReviews) {
            this(file,analysis,annotations,duplicateReviews,cancellationReviews,Map.of());
        }
        public Document(ImportFiles.Entry file, Result analysis) { this(file, analysis, Map.of(), Map.of(), Map.of()); }
        public Document(ImportFiles.Entry file, Result analysis, Map<String, ImportAnnotations.Value> annotations) {
            this(file, analysis, annotations, Map.of(), Map.of());
        }
        public Document(ImportFiles.Entry file, Result analysis, Map<String, ImportAnnotations.Value> annotations,
                Map<String, ImportTransactionDuplicates.Review> duplicateReviews) {
            this(file, analysis, annotations, duplicateReviews, Map.of());
        }
    }
    private final ImportFiles files;
    private final ObjectMapper json;
    private final Path root;
    private final Path testRoot;
    private final ImportAnnotations annotations;
    private final ImportTransactionDuplicates transactionDuplicates;
    private final ImportCardCancellations cardCancellations;
    private final ImportVatDuplicates vatDuplicates;
    private final ImportFileCurrencies fileCurrencies;

    public ImportAnalysis(ImportFiles files, ObjectMapper json, @Value("${app.data-dir}") String data) throws IOException {
        this.files = files;
        annotations = new ImportAnnotations(json, data);
        transactionDuplicates = new ImportTransactionDuplicates(json, data);
        cardCancellations = new ImportCardCancellations(json, data);
        vatDuplicates = new ImportVatDuplicates(json, data);
        fileCurrencies = new ImportFileCurrencies(json, data);
        this.json = json;
        root = Path.of(data).resolve("import-analysis");
        Files.createDirectories(root);
        testRoot = Path.of(data).resolve("import-generated-tests");
        Files.createDirectories(testRoot);
    }

    public synchronized List<Document> list() throws IOException {
        var documents = new ArrayList<Document>();
        for (var file : files.list()) {
            Path path = root.resolve(file.id() + ".json");
            Result result;
            if (Files.exists(path)) {
                result = json.readValue(Files.readString(path), Result.class);
            } else {
                boolean photo = !analyzable(file);
                result = new Result(file.id(), photo ? "PHOTO_PENDING" : "PENDING", "", List.of(), List.of());
            }
            documents.add(new Document(file, result));
        }
        try (var paths = Files.list(testRoot)) {
            for (var path : paths.filter(p -> p.getFileName().toString().endsWith(".json")).sorted().toList())
                documents.addAll(Arrays.asList(json.readValue(Files.readString(path), Document[].class)));
        }
        var state = annotations.read();
        var decorated = new ArrayList<Document>();
        var currencyState=fileCurrencies.read();
        for (var document : documents) decorated.add(withAnnotations(ImportFileCurrencies.apply(document,currencyState.values().get(document.file().id())), state));
        return vatDuplicates.apply(cardCancellations.apply(transactionDuplicates.apply(decorated)));
    }

    public synchronized Result analyze(String id) throws IOException {
        var file = files.get(id);
        if (!analyzable(file)) {
            return new Result(id, "PHOTO_PENDING", "", List.of(), List.of());
        }
        var rows = new ArrayList<Transaction>();
        var issues = new ArrayList<Issue>();
        boolean failed = false;
        try {
            if (!"application/pdf".equals(file.mediaType())) {
                var extracted = ImportExcelParser.parse(file.kind(), files.original(id), file.invoiceDirection());
                rows.addAll(extracted.rows()); issues.addAll(extracted.issues());
            } else {
                try (var pdf = Loader.loadPDF(files.original(id).toFile())) {
                    for (int page = 1; page <= pdf.getNumberOfPages(); page++) {
                        try {
                            var extracted = ImportPdfParser.parse(file.kind(), PdfPageText.read(pdf, page), page, file.invoiceDirection());
                            rows.addAll(extracted.rows());
                            issues.addAll(extracted.issues());
                        } catch (Exception e) {
                            issues.add(new Issue(page, "페이지 분석 실패. 원본 PDF의 글자와 표 배치를 확인해 주세요."));
                        }
                    }
                }
            }
        } catch (Exception e) {
            failed = true;
            issues.add(new Issue(0, "원본 자료를 읽지 못했습니다. 파일 상태를 확인한 뒤 다시 분석해 주세요."));
        }
        String status = failed ? "FAILED" : issues.isEmpty() ? "READY" : "REVIEW";
        var result = new Result(id, status, Instant.now().toString(), List.copyOf(rows), List.copyOf(issues));
        save(result);
        return result;
    }

    public synchronized void delete(String id) throws IOException {
        files.delete(id);
        annotations.removeDocument(id);
        transactionDuplicates.removeDocument(id);
        cardCancellations.removeDocument(id);
        fileCurrencies.removeDocument(id);
        // 조회 결과도 파일별 분석 JSON 안에 보관되므로 함께 제거됩니다.
        Files.deleteIfExists(root.resolve(id + ".json"));
    }

    public synchronized void saveCardReviews(Result expected, List<CardReview> reviews) throws IOException {
        if (files.list().stream().noneMatch(file -> file.id().equals(expected.id())))
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.CONFLICT,
                    "자료가 삭제되었습니다. 등록 자료 목록을 새로고침해 주세요.");
        var current = json.readValue(Files.readString(root.resolve(expected.id() + ".json")), Result.class);
        if (!current.analyzedAt().equals(expected.analyzedAt()) || !ImportFileCurrencies.apply(new Document(files.get(expected.id()),current),fileCurrencies.read().values().get(expected.id())).analysis().rows().equals(expected.rows()))
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.CONFLICT,
                    "분석 결과가 변경되었습니다. 카드 부가세 검토를 다시 실행해 주세요.");
        save(new Result(current.id(), current.status(), current.analyzedAt(), current.rows(), current.issues(), reviews));
    }

    public synchronized List<Document> clearTestReviews() throws IOException {
        for (var document : list())
            if ("application/x-receipt-generated-test".equals(document.file().mediaType())) {
                annotations.removeDocument(document.file().id());
                transactionDuplicates.removeDocument(document.file().id());
                cardCancellations.removeDocument(document.file().id());
            }
        // This directory contains only generated test snapshots, never uploaded Excel/PDF originals.
        try (var paths = Files.list(testRoot)) {
            for (var path : paths.filter(p -> p.getFileName().toString().endsWith(".json")).toList())
                Files.deleteIfExists(path);
        }
        for (var document : list()) {
            var current = document.analysis();
            var remaining = current.cardReviews().stream().filter(review -> !"TEST".equals(review.mode())).toList();
            if (remaining.size() != current.cardReviews().size()) {
                var original=json.readValue(Files.readString(root.resolve(current.id()+".json")),Result.class);
                save(new Result(original.id(),original.status(),original.analyzedAt(),original.rows(),original.issues(),remaining));
            }
        }
        return list();
    }

    public synchronized List<Document> saveTestMonth(String month, List<Document> documents) throws IOException {
        String selected = month(month);
        if (selected.isEmpty()) throw ReceiptService.bad("테스트 데이터를 넣을 월을 선택해 주세요.");
        Path temporary = Files.createTempFile(testRoot, "generated-", ".tmp");
        try {
            Files.writeString(temporary, json.writeValueAsString(documents));
            Files.move(temporary, testRoot.resolve(selected + ".json"), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally { Files.deleteIfExists(temporary); }
        return list();
    }

    private Document withAnnotations(Document document, ImportAnnotations.State state) {
        var active = new LinkedHashMap<String, ImportAnnotations.Value>();
        for (var row : document.analysis().rows()) {
            var value = state.values().get(ImportAnnotations.key(document.file().id(), row.annotationKey()));
            if (value != null) active.put(row.annotationKey(), value);
        }
        long stored = state.values().keySet().stream().filter(key -> key.startsWith(document.file().id() + "/")).count();
        var issues = new ArrayList<>(document.analysis().issues());
        if (stored > active.size()) issues.add(new Issue(0, "이전 보완 정보 " + (stored - active.size())
                + "건이 현재 분석 행과 일치하지 않습니다. 정보는 보관되어 있으며 자동 적용하지 않았습니다."));
        var reviews = document.analysis().cardReviews();
        if (document.file().kind() == ImportFiles.Kind.CARD_PDF) {
            var previous = new HashMap<String, CardReview>();
            for (var tax : reviews) previous.put(tax.page() + "/" + tax.line() + "/" + Objects.toString(tax.sheet(), ""), tax);
            var recalculated = new ArrayList<CardReview>();
            for (var row : document.analysis().rows()) {
                var tax = previous.get(row.page() + "/" + row.line() + "/" + Objects.toString(row.sheet(), ""));
                var value = active.get(row.annotationKey());
                if (tax == null && value == null) continue;
                var lookup = tax == null ? null : tax.lookup();
                String failure = tax == null ? "" : tax.lookupError();
                var decision = ImportCardVat.evaluate(row, lookup, failure, value);
                recalculated.add(new CardReview(row.page(), row.line(), row.sheet(), row.businessNumber().replace("-", ""),
                        tax == null ? "NOT_QUERIED" : tax.mode(), lookup, decision,
                        "CANDIDATE".equals(decision.code()) ? row.effectiveVat() : null,
                        tax == null ? "" : tax.checkedAt(), failure));
            }
            reviews = recalculated;
        }
        var current = document.analysis();
        return new Document(document.file(), new Result(current.id(), current.status(), current.analyzedAt(), current.rows(), issues, reviews), active, Map.of(), Map.of(), Map.of(), document.currencySetting());
    }

    public synchronized List<Document> saveFileCurrency(ImportFileCurrencies.Request request) throws IOException {
        if(request==null||request.documentId()==null)throw ReceiptService.bad("통화를 지정할 자료를 선택해 주세요.");
        var file=files.get(request.documentId());
        if(!analyzable(file))throw ReceiptService.bad("분석 가능한 카드·계좌·세금계산서 파일에 통화를 지정해 주세요.");
        var current=list().stream().filter(doc->doc.file().id().equals(file.id())).findFirst().orElseThrow();
        if("KRW".equals(request.currency())&&current.analysis().rows().stream().anyMatch(row->{
            String source=Objects.toString(row.sourceCurrency()==null?row.currency():row.sourceCurrency(),"");
            return !source.isBlank()&&!"KRW".equals(source);
        }))throw ReceiptService.bad("원본에 외화 또는 다른 통화가 기재되어 있습니다. 원화 지정은 환산 기능이 아니므로 해당 파일에 적용할 수 없습니다.");
        fileCurrencies.set(request);
        return list();
    }

    public synchronized List<Document> saveVatDuplicateDecision(ImportVatDuplicates.Request request) throws IOException {
        vatDuplicates.decide(list(),request);
        return list();
    }

    public synchronized List<Document> saveCancellationDecision(ImportCardCancellations.Request request) throws IOException {
        cardCancellations.decide(list(), request);
        return list();
    }

    public synchronized List<Document> saveDuplicateDecision(ImportTransactionDuplicates.Request request) throws IOException {
        transactionDuplicates.decide(list(), request);
        return list();
    }

    public synchronized List<Document> saveAnnotations(ImportAnnotations.Request request) throws IOException {
        if (request == null || request.edits() == null || request.edits().isEmpty() || request.edits().size() > 1000)
            throw ReceiptService.bad("저장할 보완 정보를 1~1,000건 선택해 주세요.");
        String selected = month(request.month());
        if (selected.isEmpty()) throw ReceiptService.bad("보완할 월을 선택해 주세요.");
        var allowed = new HashMap<String,Transaction>();
        for (var document : list()) {
            if (document.file().kind() == ImportFiles.Kind.RECEIPT_PHOTO) continue;
            for (var row : document.analysis().rows())
                if (ImportWorkbook.included(row, selected)) allowed.put(ImportAnnotations.key(document.file().id(), row.annotationKey()),row);
        }
        var state = annotations.read();
        var values = new LinkedHashMap<>(state.values()); var history = new ArrayList<>(state.history());
        var seen = new HashSet<String>();
        for (var edit : request.edits()) {
            if (edit == null) throw ReceiptService.bad("보완 정보 형식을 확인해 주세요.");
            String key = ImportAnnotations.key(edit.documentId(), edit.rowKey());
            if (!allowed.containsKey(key) || !seen.add(key)) throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.CONFLICT, "대상 거래가 변경되었거나 삭제되었습니다. 창을 다시 열어 확인해 주세요.");
            var before = values.get(key);
            if (!Objects.toString(edit.expectedRevision(), "").equals(before == null ? "" : before.revision()))
                throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.CONFLICT,
                        "다른 창에서 보완 정보가 변경되었습니다. 창을 다시 열어 확인해 주세요.");
            var value = ImportAnnotations.resolve(edit,before,allowed.get(key));
            values.put(key, value); history.add(new ImportAnnotations.Change(key, before, value, value.updatedAt()));
        }
        annotations.save(new ImportAnnotations.State(values, history));
        return list();
    }

    private void save(Result result) throws IOException {
        Path temporary = Files.createTempFile(root, "analysis-", ".tmp");
        try {
            Files.writeString(temporary, json.writeValueAsString(result));
            Files.move(temporary, root.resolve(result.id() + ".json"), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    static boolean analyzable(ImportFiles.Entry file) {
        if (file.kind() == ImportFiles.Kind.RECEIPT_PHOTO) return false;
        return Set.of("application/pdf", "application/vnd.ms-excel", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet").contains(file.mediaType());
    }

    static String month(String value) {
        if (value == null || value.isBlank()) return "";
        try { return YearMonth.parse(value).toString(); }
        catch (Exception e) { throw ReceiptService.bad("조회 월은 YYYY-MM 형식으로 선택해 주세요."); }
    }
}
