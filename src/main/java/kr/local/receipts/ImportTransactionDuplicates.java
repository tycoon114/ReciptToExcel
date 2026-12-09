package kr.local.receipts;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.text.Normalizer;
import java.time.Instant;
import java.util.*;
import tools.jackson.databind.ObjectMapper;

/** 파일은 보존하고 파일 간 동일 조건의 거래를 검토 전까지 집계 보류합니다. */
final class ImportTransactionDuplicates {
    public record Review(String status, String label, boolean included, String groupId, String representative,
                         String version, String reason, String decidedAt) {}
    public record Request(String member, String representative, String action, String expectedVersion) {}
    public record Decision(String representative, String action, String revision, String decidedAt) {}
    public record Change(String member, Decision before, Decision after) {}
    public record State(Map<String, Decision> decisions, List<Change> history) {
        public State { decisions = decisions == null ? Map.of() : decisions; history = history == null ? List.of() : history; }
    }
    private record Row(String member, ImportAnalysis.Document document, ImportAnalysis.Transaction row) {}
    private final Path root;
    private final ObjectMapper json;

    ImportTransactionDuplicates(ObjectMapper json, String data) throws IOException {
        this.json = json; root = Path.of(data).resolve("import-transaction-duplicates"); Files.createDirectories(root);
    }
    private State read() throws IOException {
        Path file = root.resolve("state.json");
        return Files.exists(file) ? json.readValue(Files.readString(file), State.class) : new State(Map.of(), List.of());
    }
    private void save(State state) throws IOException {
        Path temp = Files.createTempFile(root,"decisions-",".tmp");
        try {
            Files.writeString(temp,json.writeValueAsString(state));
            Files.move(temp,root.resolve("state.json"),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
        } finally { Files.deleteIfExists(temp); }
    }
    static String member(String documentId, String rowKey) { return documentId + "/" + rowKey; }
    static Review review(ImportAnalysis.Document document, ImportAnalysis.Transaction row) {
        return document.duplicateReviews().get(row.annotationKey());
    }
    static boolean included(ImportAnalysis.Document document, ImportAnalysis.Transaction row) {
        var review = review(document,row); return review == null || review.included();
    }
    static boolean pending(Review review) { return review != null && Set.of("PENDING","LATER").contains(review.status()); }
    private static String normal(String value) {
        return Normalizer.normalize(Objects.toString(value,""),Normalizer.Form.NFKC).replaceAll("\\s+","").toLowerCase(Locale.ROOT);
    }
    private static String coarseKey(ImportAnalysis.Document document, ImportAnalysis.Transaction row) {
        if (document.file().kind() == ImportFiles.Kind.RECEIPT_PHOTO || row.date() == null || !row.date().matches("[0-9]{4}-[0-9]{2}-[0-9]{2}")) return null;
        String party = normal(row.party());
        if (party.isBlank() && document.file().kind() == ImportFiles.Kind.ACCOUNT_PDF) party = normal(row.description());
        if (party.isBlank()) return null;
        Long amount = row.amount(); String direction;
        if (document.file().kind() == ImportFiles.Kind.ACCOUNT_PDF) {
            boolean deposit = row.deposit() != null && row.deposit() != 0;
            boolean withdrawal = row.withdrawal() != null && row.withdrawal() != 0;
            if (deposit == withdrawal) return null; // 0/0 또는 양쪽 기재는 자동 후보화하지 않습니다.
            direction = deposit ? "IN" : "OUT"; amount = deposit ? row.deposit() : row.withdrawal();
        } else {
            if (amount == null) return null;
            direction = (Objects.toString(row.type(),"").contains("취소") || amount < 0) ? "REVERSAL" : "NORMAL";
            if (document.file().kind() == ImportFiles.Kind.TAX_INVOICE) direction += ":" + Objects.toString(row.type(),"");
        }
        // Length prefixes keep names containing separators unambiguous.
        String currency = normal(row.currency());
        return document.file().kind()+"/"+row.date()+"/"+party.length()+":"+party+"/"+amount+"/"+currency+"/"+direction;
    }
    private static int timePrecision(String time) {
        if (time != null && time.matches("[0-9]{2}:[0-9]{2}:[0-9]{2}")) return 8;
        if (time != null && time.matches("[0-9]{2}:[0-9]{2}")) return 5;
        return 0;
    }
    private static boolean compatibleTimes(String a,String b) {
        int precision=Math.min(timePrecision(a),timePrecision(b));
        return precision==0 || a.substring(0,precision).equals(b.substring(0,precision));
    }
    /** 보류 중인 시각 미기재 행이 서로 다른 기존 시각을 하나로 합치지 않도록 기준 행만 색인합니다. */
    private static final class TimeIndex {
        private record Ranked(Row row,int order) {}
        private final Map<String,Ranked> seconds=new HashMap<>(),minutes=new HashMap<>(),minuteOnly=new HashMap<>();
        private Ranked any,unknown; private int next;
        private Ranked first(Ranked a,Ranked b) { return a==null?b:b==null?a:a.order()<b.order()?a:b; }
        Row find(String time) {
            int precision=timePrecision(time); Ranked found=unknown;
            if(precision==0)found=any;
            else if(precision==5)found=first(found,minutes.get(time));
            else found=first(first(found,seconds.get(time)),minuteOnly.get(time.substring(0,5)));
            return found==null?null:found.row();
        }
        void add(Row row) {
            var value=new Ranked(row,next++);if(any==null)any=value;
            String time=row.row().time();int precision=timePrecision(time);
            if(precision==0){if(unknown==null)unknown=value;return;}
            minutes.putIfAbsent(time.substring(0,5),value);
            if(precision==5)minuteOnly.putIfAbsent(time,value);else seconds.putIfAbsent(time,value);
        }
    }
    private static String hash(String value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); }
        catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }
    List<ImportAnalysis.Document> apply(List<ImportAnalysis.Document> documents) throws IOException {
        var state = read(); var buckets = new LinkedHashMap<String,List<Row>>();
        var ordered = new ArrayList<>(documents);
        ordered.sort(Comparator.comparing((ImportAnalysis.Document document)->Objects.toString(document.file().uploadedAt(),""))
                .thenComparing(document->document.file().id()));
        for (var document : ordered) for (var row : document.analysis().rows()) {
            String key = coarseKey(document,row); if (key == null) continue;
            buckets.computeIfAbsent(key,ignored->new ArrayList<>()).add(new Row(member(document.file().id(),row.annotationKey()),document,row));
        }
        var results = new HashMap<String,Map<String,Review>>();
        for (var bucket : buckets.entrySet()) {
            var members = bucket.getValue();
            if (members.stream().map(item->item.document().file().id()).distinct().limit(2).count()<2) continue;
            String groupId = hash(bucket.getKey());
            var material = new StringBuilder(groupId);
            for (var item : members) {
                material.append('/').append(item.member());
                var decision = state.decisions().get(item.member());
                if (decision != null) material.append(':').append(decision.revision());
            }
            String version = hash(material.toString());
            var roots = new TimeIndex();
            var earlier = new HashMap<String,Row>(); var groupReviews = new HashMap<String,Review>();
            for (var item : members) {
                String documentId = item.document().file().id();
                Row rootRow = roots.find(item.row().time());
                if (rootRow == null || rootRow.document().file().id().equals(documentId)) {
                    roots.add(item);
                    groupReviews.put(item.member(),new Review("PRIMARY","기존 거래 · 집계 포함",true,groupId,item.member(),version,
                            "이 조건으로 먼저 등록된 거래입니다. 기존 파일 안의 반복 거래와 서로 다른 시각의 거래는 보존합니다.",""));
                } else {
                    boolean noTime = Math.min(timePrecision(item.row().time()),timePrecision(rootRow.row().time()))==0;
                    String reason = "같은 종류의 다른 파일에서 거래일"+(noTime?"":"시")+"·거래처·금액이 같은 후보입니다. "
                            +(noTime?"시각이 없는 자료가 있어 날짜 기준으로 비교했습니다. ":"")
                            +"카드·계좌 식별정보가 없으면 다른 카드·계좌의 별개 거래일 수 있습니다. 확인 전 새 행만 집계 보류합니다.";
                    Decision decision = state.decisions().get(item.member());
                    Row selected = decision == null ? null : earlier.get(decision.representative());
                    Review selectedReview = selected == null ? null : groupReviews.get(selected.member());
                    boolean valid = selected != null && !selected.document().file().id().equals(documentId)
                            && selectedReview != null && selectedReview.included() && compatibleTimes(item.row().time(),selected.row().time());
                    String status = valid ? decision.action() : "PENDING";
                    String representative = valid ? selected.member() : rootRow.member();
                    boolean include = "SEPARATE".equals(status);
                    String label = switch(status) {
                        case "SAME" -> "같은 거래 · 중복 제외";
                        case "SEPARATE" -> "별개 거래 · 집계 포함";
                        case "LATER" -> "나중에 확인 · 집계 보류";
                        default -> "중복 의심 · 집계 보류";
                    };
                    if (valid) reason = switch(status) {
                        case "SAME" -> "사용자가 같은 거래로 확인했습니다. 기존 거래만 반영하고 이 원본 행은 집계에서 제외합니다.";
                        case "SEPARATE" -> "사용자가 별개 거래로 확인했습니다. 기존 거래와 이 거래를 각각 다른 행으로 반영합니다.";
                        default -> "사용자가 나중에 확인하기로 했습니다. 기존 거래는 유지하고 이 원본 행은 집계 보류합니다.";
                    };
                    if (!valid && decision != null) reason = "비교 대상 변경으로 이전 판단을 자동 적용하지 않았습니다. " + reason;
                    groupReviews.put(item.member(),new Review(status,label,include,groupId,representative,version,reason,valid?decision.decidedAt():""));
                }
                earlier.put(item.member(),item);
            }
            if (groupReviews.values().stream().allMatch(review->"PRIMARY".equals(review.status()))) continue;
            for (var item : members) results.computeIfAbsent(item.document().file().id(),ignored->new LinkedHashMap<>())
                    .put(item.row().annotationKey(),groupReviews.get(item.member()));
        }
        var output = new ArrayList<ImportAnalysis.Document>();
        for (var document : documents) output.add(new ImportAnalysis.Document(document.file(),document.analysis(),document.annotations(),
                results.getOrDefault(document.file().id(),Map.of()),document.cancellationReviews(),document.vatDuplicateReviews(),document.currencySetting()));
        return List.copyOf(output);
    }
    void decide(List<ImportAnalysis.Document> documents, Request request) throws IOException {
        if (request == null || !Set.of("SAME","SEPARATE","LATER").contains(Objects.toString(request.action(),"")))
            throw ReceiptService.bad("같은 거래·별개 거래·나중에 확인 중 선택해 주세요.");
        var rows = new LinkedHashMap<String,Row>(); var reviews = new HashMap<String,Review>();
        var ordered = new ArrayList<>(documents);
        ordered.sort(Comparator.comparing((ImportAnalysis.Document doc)->Objects.toString(doc.file().uploadedAt(),"")).thenComparing(doc->doc.file().id()));
        for (var document : ordered) for (var row : document.analysis().rows()) {
            String key = member(document.file().id(),row.annotationKey());rows.put(key,new Row(key,document,row));
            var review=review(document,row);if(review!=null)reviews.put(key,review);
        }
        var target = rows.get(request.member()); var current = reviews.get(request.member());
        if (target==null || current==null || "PRIMARY".equals(current.status()) || !current.version().equals(request.expectedVersion()))
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.CONFLICT,"거래 또는 비교 결과가 변경되었습니다. 목록을 새로고침한 뒤 확인해 주세요.");
        String representative = request.representative()==null ? current.representative() : request.representative();
        var parent = rows.get(representative); var parentReview = reviews.get(representative);
        if (parent==null || parentReview==null || !parentReview.included() || !current.groupId().equals(parentReview.groupId())
                || parent.document().file().id().equals(target.document().file().id())
                || !compatibleTimes(parent.row().time(),target.row().time()))
            throw ReceiptService.bad("같은 후보 그룹의 기존 집계 거래를 비교 대상으로 선택해 주세요.");
        boolean before = false;
        for (var key : rows.keySet()) { if(key.equals(representative))before=true;if(key.equals(request.member()))break; }
        if(!before)throw ReceiptService.bad("현재 거래보다 먼저 등록된 비교 대상을 선택해 주세요.");
        var state=read();var decisions=new LinkedHashMap<>(state.decisions());var history=new ArrayList<>(state.history());
        var value=new Decision(representative,request.action(),UUID.randomUUID().toString(),Instant.now().toString());
        history.add(new Change(request.member(),decisions.put(request.member(),value),value));save(new State(decisions,history));
    }
    void removeDocument(String id) throws IOException {
        var state=read();var decisions=new LinkedHashMap<>(state.decisions());String prefix=id+"/";
        decisions.entrySet().removeIf(entry->entry.getKey().startsWith(prefix)||entry.getValue().representative().startsWith(prefix));
        var history=state.history().stream().filter(change->!change.member().startsWith(prefix)&&!change.after().representative().startsWith(prefix)).toList();
        if(decisions.size()!=state.decisions().size()||history.size()!=state.history().size())save(new State(decisions,history));
    }
}
