package kr.local.receipts;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.time.Instant;
import java.util.*;
import tools.jackson.databind.ObjectMapper;

/** 원본 금액과 분리한 사용자 보완 정보와 변경 이력. ImportAnalysis의 잠금 안에서 사용합니다. */
final class ImportAnnotations {
    static final Set<String> PURPOSES = Set.of("", "직원 식사", "거래처 식사·접대", "사무용품", "통신비", "임차료", "차량 관련", "회의", "출장·교통", "기타");
    static final Set<String> RELATIONS = Set.of("미확인", "업무용", "개인용", "혼합");
    public record Value(String purpose, String businessRelation, String memo, String updatedAt, String revision, String description, String confirmedAt) {
        public Value { confirmedAt=Objects.toString(confirmedAt,""); }
        public Value(String purpose,String businessRelation,String memo,String updatedAt,String revision,String description) {
            this(purpose,businessRelation,memo,updatedAt,revision,description,"");
        }
        @com.fasterxml.jackson.annotation.JsonProperty(value="inputStatus",access=com.fasterxml.jackson.annotation.JsonProperty.Access.READ_ONLY)
        public String inputStatus(){return status(this);}
        @com.fasterxml.jackson.annotation.JsonProperty(value="inputStatusLabel",access=com.fasterxml.jackson.annotation.JsonProperty.Access.READ_ONLY)
        public String inputStatusLabel(){return label(this);}
        public Value(String purpose, String businessRelation, String memo, String updatedAt, String revision) {
            this(purpose, businessRelation, memo, updatedAt, revision, null);
        }
    }
    public record Edit(String documentId, String rowKey, String expectedRevision, String purpose, String businessRelation, String memo, String description, String confirmationAction) {
        public Edit(String documentId,String rowKey,String expectedRevision,String purpose,String businessRelation,String memo,String description) {
            this(documentId,rowKey,expectedRevision,purpose,businessRelation,memo,description,"KEEP");
        }
        public Edit(String documentId, String rowKey, String expectedRevision, String purpose, String businessRelation, String memo) {
            this(documentId, rowKey, expectedRevision, purpose, businessRelation, memo, null);
        }
    }
    public record Request(String month, List<Edit> edits) {}
    public record Change(String key, Value before, Value after, String changedAt) {}
    public record State(Map<String, Value> values, List<Change> history) {}
    private final Path root;
    private final ObjectMapper json;

    ImportAnnotations(ObjectMapper json, String data) throws IOException {
        this.json = json; root = Path.of(data).resolve("import-annotations"); Files.createDirectories(root);
    }
    State read() throws IOException {
        Path path = root.resolve("state.json");
        return Files.exists(path) ? json.readValue(Files.readString(path), State.class) : new State(Map.of(), List.of());
    }
    void save(State state) throws IOException {
        Path temporary = Files.createTempFile(root, "annotations-", ".tmp");
        try {
            Files.writeString(temporary, json.writeValueAsString(state));
            Files.move(temporary, root.resolve("state.json"), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally { Files.deleteIfExists(temporary); }
    }
    void removeDocument(String id) throws IOException {
        var state = read(); var values = new LinkedHashMap<>(state.values());
        boolean removed = values.keySet().removeIf(key -> key.startsWith(id + "/"));
        var history = state.history().stream().filter(change -> !change.key().startsWith(id + "/")).toList();
        if (removed || history.size() != state.history().size()) save(new State(values, history));
    }
    static String key(String documentId, String rowKey) { return documentId + "/" + rowKey; }
    static String fingerprint(ImportAnalysis.Transaction row) {
        // Coordinates plus all source fields: never transfer user input based only on date/amount.
        var fields = Arrays.asList(row.page(), row.line(), row.sheet(), row.date(), row.time(), row.party(),
                row.businessNumber(), row.type(), row.reference(), row.originalReference(), row.amount(), row.supply(), row.vat(),
                row.deposit(), row.withdrawal(), row.balance(), row.description(), row.sourceCurrency()==null?row.currency():row.sourceCurrency());
        var text = new StringBuilder();
        for (var field : fields) {
            String value = field == null ? "<null>" : field.toString();
            text.append(value.length()).append(':').append(value);
        }
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.toString().getBytes(StandardCharsets.UTF_8))); }
        catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }
    static Value value(Edit edit) {
        String purpose = Objects.toString(edit.purpose(), "").strip();
        String relation = Objects.toString(edit.businessRelation(), "미확인").strip();
        String memo = Objects.toString(edit.memo(), "").strip();
        if (!PURPOSES.contains(purpose) || !RELATIONS.contains(relation) || (memo.length() > 2000 || edit.description() != null && edit.description().length() > 2000))
            throw ReceiptService.bad("사용 목적·업무 관련성을 확인하고 적요·메모는 각각 2,000자 이하로 입력해 주세요.");
        return new Value(purpose, relation, memo, Instant.now().toString(), UUID.randomUUID().toString(), edit.description() == null ? null : edit.description().strip());
    }
    static boolean complete(Value value){
        return value!=null&&!Objects.toString(value.purpose(),"").isBlank()
                &&Set.of("업무용","개인용","혼합").contains(Objects.toString(value.businessRelation(),""));
    }
    static String status(Value value){return !complete(value)?"EMPTY":value.confirmedAt().isBlank()?"ENTERED":"CONFIRMED";}
    static String label(Value value){return switch(status(value)){case "CONFIRMED"->"사용자 확인 완료";case "ENTERED"->"입력됨";default->"미입력";};}
    static Value resolve(Edit edit,Value before,ImportAnalysis.Transaction row){
        var normalized=value(edit);
        String description=edit.description()==null&&before!=null?before.description():normalized.description();
        var next=new Value(normalized.purpose(),normalized.businessRelation(),normalized.memo(),normalized.updatedAt(),normalized.revision(),description);
        String action=Objects.toString(edit.confirmationAction(),"KEEP");
        if(!Set.of("KEEP","CONFIRM","UNCONFIRM").contains(action))throw ReceiptService.bad("확인 완료·확인 해제 요청을 확인해 주세요.");
        boolean same=before!=null&&Objects.equals(before.purpose(),next.purpose())&&Objects.equals(before.businessRelation(),next.businessRelation())
                &&Objects.equals(before.memo(),next.memo())&&effectiveDescription(row,before).equals(effectiveDescription(row,next));
        String confirmed=same?before.confirmedAt():"";
        if("UNCONFIRM".equals(action))confirmed="";
        if("CONFIRM".equals(action)){
            if(!complete(next))throw ReceiptService.bad("사용 목적과 업무 관련성을 입력한 거래만 사용자 확인 완료로 저장할 수 있습니다.");
            confirmed=Instant.now().toString();
        }
        return new Value(next.purpose(),next.businessRelation(),next.memo(),next.updatedAt(),next.revision(),next.description(),confirmed);
    }
    static String category(Value value) {
        return switch (value.purpose()) {
            case "직원 식사" -> "복리후생비";
            case "거래처 식사·접대" -> "접대비";
            case "사무용품" -> "소모품비";
            case "통신비" -> "통신비";
            case "임차료" -> "지급임차료";
            case "회의" -> "회의비";
            case "출장·교통", "차량 관련" -> "여비교통비";
            default -> ReceiptAnalyzer.classify(description(value));
        };
    }
    static String description(Value value) {
        String purpose = "통신비".equals(value.purpose()) ? "사무실 통신요금" : value.purpose();
        return (purpose + " " + Objects.toString(value.description(), "") + " " + value.memo()).strip();
    }
    static String effectiveDescription(ImportAnalysis.Transaction row, Value value) {
        return value == null || value.description() == null ? Objects.toString(row.description(), "") : value.description();
    }
}
