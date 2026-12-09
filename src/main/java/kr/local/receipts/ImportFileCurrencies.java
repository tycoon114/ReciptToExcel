package kr.local.receipts;

import java.io.IOException;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import tools.jackson.databind.ObjectMapper;

/** User-confirmed file currency is separate from source bytes and stored extraction results. */
final class ImportFileCurrencies {
    public record Value(String currency,String updatedAt,String revision) {}
    public record Request(String documentId,String currency,String expectedRevision) {}
    public record Change(String documentId,Value before,Value after) {}
    public record State(Map<String,Value> values,List<Change> history) {
        public State { values=values==null?Map.of():values;history=history==null?List.of():history; }
    }
    private final ObjectMapper json;
    private final Path root;
    ImportFileCurrencies(ObjectMapper json,String data) throws IOException {
        this.json=json;root=Path.of(data).resolve("import-file-currencies");Files.createDirectories(root);
    }
    State read() throws IOException {
        var path=root.resolve("state.json");return Files.exists(path)?json.readValue(Files.readString(path),State.class):new State(Map.of(),List.of());
    }
    private void save(State state) throws IOException {
        var temp=Files.createTempFile(root,"currencies-",".tmp");
        try{Files.writeString(temp,json.writeValueAsString(state));Files.move(temp,root.resolve("state.json"),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);}
        finally{Files.deleteIfExists(temp);}
    }
    void set(Request request) throws IOException {
        if(request==null||!Set.of("","KRW").contains(Objects.toString(request.currency(),"INVALID")))
            throw ReceiptService.bad("원본 통화 사용 또는 KRW(원화)를 선택해 주세요.");
        var state=read();var previous=state.values().get(request.documentId());
        if(!Objects.toString(request.expectedRevision(),"").equals(previous==null?"":previous.revision()))
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.CONFLICT,"다른 창에서 통화 설정을 변경했습니다. 등록한 자료를 새로고침해 주세요.");
        var values=new LinkedHashMap<>(state.values());var history=new ArrayList<>(state.history());
        var next=new Value(request.currency(),Instant.now().toString(),UUID.randomUUID().toString());
        values.put(request.documentId(),next);history.add(new Change(request.documentId(),previous,next));save(new State(values,history));
    }
    void removeDocument(String id) throws IOException {
        var state=read();if(!state.values().containsKey(id))return;
        var values=new LinkedHashMap<>(state.values());values.remove(id);
        save(new State(values,state.history().stream().filter(x->!id.equals(x.documentId())).toList()));
    }
    static ImportAnalysis.Document apply(ImportAnalysis.Document document,Value setting) {
        var result=document.analysis();
        if(setting==null||!"KRW".equals(setting.currency()))
            return new ImportAnalysis.Document(document.file(),result,document.annotations(),document.duplicateReviews(),document.cancellationReviews(),document.vatDuplicateReviews(),setting);
        var rows=new ArrayList<ImportAnalysis.Transaction>();var replacements=new HashMap<String,String>();
        for(var row:result.rows()){
            if(!Objects.toString(row.currency(),"").isBlank()){rows.add(row);continue;}
            String warning=clean(row.warning());
            rows.add(new ImportAnalysis.Transaction(row.page(),row.line(),row.date(),row.time(),row.party(),row.businessNumber(),row.type(),row.reference(),row.originalReference(),
                    row.amount(),row.supply(),row.vat(),row.deposit(),row.withdrawal(),row.balance(),row.description(),"KRW",warning,row.sheet(),
                    row.sourceCurrency()==null?row.currency():row.sourceCurrency(),row.cardAmountInput()));
            replacements.put(row.page()+"/"+Objects.toString(row.sheet(),"")+"/"+row.line()+"행 "+row.warning(),warning.isEmpty()?"":row.line()+"행 "+warning);
        }
        var issues=new ArrayList<ImportAnalysis.Issue>();
        for(var issue:result.issues()){
            String changed=replacements.get(issue.page()+"/"+Objects.toString(issue.sheet(),"")+"/"+issue.message());
            if(changed==null)issues.add(issue);else if(!changed.isEmpty())issues.add(new ImportAnalysis.Issue(issue.page(),changed,issue.sheet()));
        }
        String status=Set.of("READY","REVIEW").contains(result.status())?(issues.isEmpty()?"READY":"REVIEW"):result.status();
        return new ImportAnalysis.Document(document.file(),new ImportAnalysis.Result(result.id(),status,result.analyzedAt(),List.copyOf(rows),List.copyOf(issues),result.cardReviews()),
                document.annotations(),document.duplicateReviews(),document.cancellationReviews(),document.vatDuplicateReviews(),setting);
    }
    private static String clean(String warning) {
        return Arrays.stream(Objects.toString(warning,"").split(" / "))
                .filter(x->!x.equals("통화 미확인 · 월별 원화 합계에서 제외")).collect(java.util.stream.Collectors.joining(" / "));
    }
}
