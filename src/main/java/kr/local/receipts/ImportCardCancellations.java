package kr.local.receipts;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.text.Normalizer;
import java.time.Instant;
import java.util.*;
import tools.jackson.databind.ObjectMapper;

/** 원본·중복 판단·국세청 조회를 바꾸지 않고, 집계 대상 카드의 취소 연결과 세액 조정만 계산합니다. */
final class ImportCardCancellations {
    public record Review(String status,String label,String role,String original,List<String> candidates,
            Long baseVat,Long adjustmentVat,Long heldVat,Long effectiveVat,boolean needsReview,
            boolean crossMonth,String reason,String version) {}
    public record Request(String member,String original,String action,String expectedVersion) {}
    public record Decision(String original,String action,String updatedAt,String revision) {}
    public record Change(String member,Decision before,Decision after) {}
    public record State(Map<String,Decision> decisions,List<Change> history) {
        public State { decisions=decisions==null?Map.of():decisions;history=history==null?List.of():history; }
    }
    private record Item(String key,ImportAnalysis.Document document,ImportAnalysis.Transaction row,ImportAnalysis.CardReview tax) {}
    private final ObjectMapper json;
    private final Path root;
    ImportCardCancellations(ObjectMapper json,String data) throws IOException {
        this.json=json;root=Path.of(data).resolve("import-card-cancellations");Files.createDirectories(root);
    }
    private State read() throws IOException {
        var path=root.resolve("state.json");return Files.exists(path)?json.readValue(Files.readString(path),State.class):new State(Map.of(),List.of());
    }
    private void save(State state) throws IOException {
        var path=Files.createTempFile(root,"links-",".tmp");
        try { Files.writeString(path,json.writeValueAsString(state));Files.move(path,root.resolve("state.json"),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING); }
        finally { Files.deleteIfExists(path); }
    }
    static String member(ImportAnalysis.Document document,ImportAnalysis.Transaction row) {
        return document.file().id()+"/"+row.annotationKey();
    }
    static Review review(ImportAnalysis.Document document,ImportAnalysis.Transaction row) { return document.cancellationReviews().get(row.annotationKey()); }
    static boolean cancellation(ImportAnalysis.Transaction row) {
        String type=Objects.toString(row.type(),"");
        return row.amount()!=null && row.amount()<0 || type.contains("취소") || type.contains("환불");
    }
    static Long base(ImportAnalysis.Transaction row,ImportAnalysis.CardReview tax) {
        if(cancellation(row))return 0L;
        if(tax==null)return null;
        if(tax.candidateVat()!=null)return tax.candidateVat();
        return Set.of("NON_DEDUCTIBLE","NO_VAT").contains(tax.review().code())?0L:null;
    }
    private static ImportAnalysis.CardReview tax(Item item) { return item.tax(); }
    private static String taxKey(int page,int line,String sheet) { return page+"/"+line+"/"+Objects.toString(sheet,""); }
    static Long effective(ImportAnalysis.Document document,ImportAnalysis.Transaction row,ImportAnalysis.CardReview tax) {
        var review=review(document,row);return review==null?(tax==null?null:tax.candidateVat()):review.effectiveVat();
    }
    static boolean needsReview(ImportAnalysis.Document document,ImportAnalysis.Transaction row,ImportAnalysis.CardReview tax) {
        var review=review(document,row);
        if(review!=null) {
            if(review.needsReview())return true;
            if(Set.of("FULL_LINKED","PARTIAL_LINKED","ORIGINAL_LINKED").contains(review.status()) && review.effectiveVat()!=null)return false;
        }
        return tax==null || "REVIEW".equals(tax.review().code());
    }
    static Long remaining(Review original,Review cancellation) {
        return original==null||original.baseVat()==null||cancellation.adjustmentVat()==null?null:
                Long.valueOf(original.baseVat()+cancellation.adjustmentVat());
    }
    /** Partial adjustments use documented tax amounts, never a percentage of the refunded price. */
    private static String partialProblem(ImportAnalysis.Transaction original,ImportAnalysis.Transaction cancel,Long candidate) {
        if(cancel.amount()==null||cancel.amount()>=0||cancel.amount()==Long.MIN_VALUE||original.amount()<=-cancel.amount())
            return "부분 취소금액은 원거래보다 작아야 합니다. 원본 금액과 취소 구분을 확인하세요.";
        if(original.vat()==null||cancel.vat()==null)return "원거래 또는 부분 취소의 부가세가 미기재입니다. 취소금액으로 세액을 추정하지 않습니다.";
        long before=original.vat(),cancelled=cancel.vat();
        if(before<0||cancelled>0||cancelled< -before||before>original.amount()||cancelled<cancel.amount()
                ||before+cancelled>original.amount()+cancel.amount())
            return "부분 취소 세액의 부호·한도 또는 남은 금액과 세액이 맞지 않습니다. 원본을 확인하세요.";
        for(var row:List.of(original,cancel))if(row.supply()!=null&& !"MATCH".equals(ImportAmountValidation.evaluate(row).code()))
            return "원거래 또는 부분 취소의 공급가액 + 부가세가 합계금액과 맞지 않습니다.";
        if(original.supply()!=null&&original.supply()<0||cancel.supply()!=null&&cancel.supply()>0
                ||original.supply()!=null&&cancel.supply()!=null&&cancel.supply()< -original.supply())
            return "부분 취소 공급가액의 부호 또는 원거래 한도를 확인하세요.";
        if(candidate==null)return "원거래의 부가세 공제 검토가 미완료입니다. 과세유형·사용 목적·업무 관련성을 확인하세요.";
        if(candidate!=0&&!candidate.equals(original.vat()))return "원거래 공제 후보와 원본 세액이 달라 부분 취소 공제 조정은 별도 검토가 필요합니다.";
        return "";
    }
    private static String normal(String value) { return Normalizer.normalize(Objects.toString(value,""),Normalizer.Form.NFKC).replaceAll("\\s+","").toLowerCase(Locale.ROOT); }
    private static String reference(String value) {
        String key=normal(value);return Set.of("","-","해당없음").contains(key)?"":key;
    }
    private static String group(ImportAnalysis.Transaction row) {
        String party=normal(row.party()),currency=normal(row.currency());
        return party.isEmpty()||currency.isEmpty()?null:party.length()+":"+party+"/"+currency;
    }
    private static boolean earlier(ImportAnalysis.Transaction original,ImportAnalysis.Transaction cancel) {
        if(original.date()==null || cancel.date()==null || !original.date().matches("[0-9]{4}-[0-9]{2}-[0-9]{2}") || !cancel.date().matches("[0-9]{4}-[0-9]{2}-[0-9]{2}"))return false;
        int order=original.date().compareTo(cancel.date());if(order!=0)return order<0;
        String a=Objects.toString(original.time(),""),b=Objects.toString(cancel.time(),"");
        return a.isEmpty()||b.isEmpty()||a.compareTo(b)<=0;
    }
    private static String hash(String value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); }
        catch(NoSuchAlgorithmException error){throw new IllegalStateException(error);}
    }
    List<ImportAnalysis.Document> apply(List<ImportAnalysis.Document> documents) throws IOException {
        var state=read();
        var byReference=new HashMap<String,List<Item>>();var byAmount=new HashMap<String,List<Item>>();var byGroup=new HashMap<String,List<Item>>();
        var cancels=new ArrayList<Item>();var material=new StringBuilder();
        for(var document:documents)if(document.file().kind()==ImportFiles.Kind.CARD_PDF) {
          var byRow=new HashMap<String,ImportAnalysis.CardReview>();
          for(var tax:document.analysis().cardReviews())byRow.put(taxKey(tax.page(),tax.line(),tax.sheet()),tax);
          for(var row:document.analysis().rows()) {
            if(!ImportTransactionDuplicates.included(document,row))continue;
            var item=new Item(member(document,row),document,row,byRow.get(taxKey(row.page(),row.line(),row.sheet())));material.append('/').append(item.key());
            if(cancellation(row)){cancels.add(item);continue;}
            if(row.amount()==null || row.amount()<=0 || group(row)==null)continue;
            String ref=reference(row.reference());if(!ref.isEmpty())byReference.computeIfAbsent(group(row)+"/"+ref,k->new ArrayList<>()).add(item);
            byAmount.computeIfAbsent(group(row)+"/"+row.amount(),k->new ArrayList<>()).add(item);
            byGroup.computeIfAbsent(group(row),k->new ArrayList<>()).add(item);
          }
        }
        for(var entry:new TreeMap<>(state.decisions()).entrySet())material.append('/').append(entry.getKey()).append(':').append(entry.getValue().revision());
        String version=hash(material.toString());
        var candidates=new LinkedHashMap<String,List<Item>>();var chosen=new HashMap<String,Item>();
        var related=new HashMap<String,List<Item>>();
        for(var cancel:cancels) {
            var row=cancel.row();String ref=reference(row.originalReference());
            List<Item> found=List.of();
            if(row.amount()!=null && row.amount()<0 && row.amount()!=Long.MIN_VALUE && group(row)!=null) {
                var pool=ref.isEmpty()?byAmount.getOrDefault(group(row)+"/"+(-row.amount()),List.of())
                        :byReference.getOrDefault(group(row)+"/"+ref,List.of());
                // No reference: larger same-merchant purchases are candidates only, requiring manual confirmation.
                if(ref.isEmpty()&&pool.isEmpty())pool=byGroup.getOrDefault(group(row),List.of());
                found=pool.stream().filter(item->earlier(item.row(),row) && item.row().amount()>=-row.amount()).toList();
            }
            candidates.put(cancel.key(),found);
            var decision=state.decisions().get(cancel.key());
            Item selected=decision==null || !"LINK".equals(decision.action())?null:found.stream().filter(item->item.key().equals(decision.original())).findFirst().orElse(null);
            if(selected==null && decision==null && !ref.isEmpty() && found.size()==1)selected=found.get(0);
            if(selected!=null)chosen.put(cancel.key(),selected);
            List<Item> affected=selected==null?found:List.of(selected);
            for(var original:affected)related.computeIfAbsent(original.key(),key->new ArrayList<>()).add(cancel);
        }
        var reviews=new HashMap<String,Review>();
        for(var cancel:cancels) {
            var row=cancel.row();var found=candidates.get(cancel.key());var original=chosen.get(cancel.key());
            String status,label,reason;Long adjustment=null,effective=null;boolean needsReview=true,cross=false;
            if(original==null) {
                status=found.isEmpty()?"UNMATCHED":found.size()>1?"AMBIGUOUS":"NEEDS_LINK";
                label=found.isEmpty()?"검토 필요 · 원거래 미확인":"검토 필요 · 원거래 연결 확인";
                reason=found.isEmpty()?"원거래를 찾지 못했습니다. 다른 달의 원본·원승인번호와 부분 취소 여부를 확인하세요.":"원승인번호가 없거나 비교 가능한 원거래가 여러 건입니다. 전액·부분 취소의 원거래를 선택해 연결을 확인하세요.";
                if(state.decisions().containsKey(cancel.key()) && "REVIEW".equals(state.decisions().get(cancel.key()).action()))reason="사용자가 연결을 해제했습니다. 원거래를 다시 확인하세요.";
                if(found.size()==1 && row.amount()!=null && found.get(0).row().amount()!=-row.amount()) {
                    status="PARTIAL";label="검토 필요 · 부분 취소";reason="원거래보다 취소금액이 적습니다. 원거래 연결을 확인한 뒤 양쪽 부가세가 확인되는 경우에만 조정합니다.";
                }
                if(!found.isEmpty() && Objects.toString(row.type(),"").contains("부분")) {
                    status="PARTIAL";label="검토 필요 · 부분 취소";reason="부분 취소로 기재된 내역입니다. 원거래와 취소 세액을 확인해야 합니다.";
                }
            } else {
                cross=!original.row().date().substring(0,7).equals(row.date().substring(0,7));
                Long originalVat=base(original.row(),tax(original));
                if(related.get(original.key()).size()>1) {
                    status="CONFLICT";label="검토 필요 · 복수 취소";reason="같은 원거래에 여러 취소가 연결되거나 연결 후보로 남았습니다. 전액·부분 취소 중복 여부를 확인하세요.";
                } else if(Objects.toString(row.type(),"").contains("부분") || row.amount()==null || original.row().amount()!=-row.amount()) {
                    String problem=partialProblem(original.row(),row,originalVat);
                    if(!problem.isEmpty()) {
                        status="PARTIAL";label="부분 취소 연결 · 검토 필요";reason=problem;
                    } else {
                        status="PARTIAL_LINKED";label="부분 취소 연결";
                        adjustment=originalVat==0?Long.valueOf(0):row.vat();effective=adjustment;needsReview=cross;
                        reason="원거래와 부분 취소의 기재 세액을 확인해 취소 행에 조정했습니다. 원본 두 행과 금액은 유지합니다. 남은 공제 후보: "+(originalVat+adjustment)+"원.";
                        if(originalVat==0)reason+=" 원거래가 불공제 또는 세액 없음으로 판단되어 공제 조정은 0원입니다.";
                    }
                } else if(originalVat==null || row.vat()!=null && original.row().vat()!=null && row.vat().longValue()!=-original.row().vat()
                        || row.supply()!=null && original.row().supply()!=null && row.supply().longValue()!=-original.row().supply()) {
                    status="FULL_VAT_REVIEW";label="전액 취소 연결 · 세액 검토 필요";reason="원거래의 공제 검토가 미완료이거나 취소 공급가액·세액이 원거래와 맞지 않습니다. 자동 세액 조정은 보류합니다.";
                } else {
                    status="FULL_LINKED";label="전액 취소 연결";adjustment=-originalVat;effective=adjustment;needsReview=cross;
                    reason="원사용과 전액 취소를 각각 보존합니다. 사용액은 음수 원본으로 한 번만 차감하고, 원거래 공제 후보만 취소 행에서 반대로 조정합니다.";
                    if(row.vat()==null)reason+=" 취소 세액 미기재: 원거래 공제 후보를 기준으로 계산한 조정값이며 원본 세액은 바꾸지 않았습니다.";
                }
                if(cross)reason+=" 다른 월의 원거래입니다. 조정은 자료 기재일 기준의 세무사 검토용이며 신고 반영 기간은 별도 확인하세요.";
            }
            String originalKey=original==null?"":original.key();
            reviews.put(cancel.key(),new Review(status,label,"CANCELLATION",originalKey,found.stream().map(Item::key).toList(),0L,
                    adjustment,0L,effective,needsReview,cross,reason,version));
            for(var affected:original==null?found:List.of(original)) {
                Long base=base(affected.row(),tax(affected));boolean linked=Set.of("FULL_LINKED","PARTIAL_LINKED").contains(status);
                String originalLabel=linked?("PARTIAL_LINKED".equals(status)?"원거래 · 부분 취소 연결":"원거래 · 전액 취소 연결"):"원거래 · 취소 조정 검토 필요";
                reviews.put(affected.key(),new Review(linked?"ORIGINAL_LINKED":"ORIGINAL_REVIEW",originalLabel,"ORIGINAL",affected.key(),
                        related.get(affected.key()).stream().map(Item::key).toList(),base,0L,linked?Long.valueOf(0):base,
                        linked?base:null,!linked||cross,cross,linked?reason:"연결 미확정·세액 미확인·모순으로 원거래 공제 후보를 소계에서 보류했습니다. "+reason,version));
            }
        }
        var output=new ArrayList<ImportAnalysis.Document>();
        for(var document:documents) {
            var active=new LinkedHashMap<String,Review>();
            for(var row:document.analysis().rows()){var value=reviews.get(member(document,row));if(value!=null)active.put(row.annotationKey(),value);}
            output.add(new ImportAnalysis.Document(document.file(),document.analysis(),document.annotations(),document.duplicateReviews(),active,document.vatDuplicateReviews(),document.currencySetting()));
        }
        return List.copyOf(output);
    }
    void decide(List<ImportAnalysis.Document> documents,Request request) throws IOException {
        if(request==null || !Set.of("LINK","REVIEW").contains(Objects.toString(request.action(),"")))throw ReceiptService.bad("연결 확인 또는 연결 해제를 선택해 주세요.");
        var items=new HashMap<String,Item>();
        for(var document:documents)for(var row:document.analysis().rows())items.put(member(document,row),new Item(member(document,row),document,row,null));
        var item=items.get(request.member());var current=item==null?null:review(item.document(),item.row());
        if(current==null || !"CANCELLATION".equals(current.role()) || !current.version().equals(request.expectedVersion()))
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.CONFLICT,"취소 연결 결과가 변경되었습니다. 월별 결과를 새로 불러와 주세요.");
        if("LINK".equals(request.action())) {
            var original=items.get(request.original());
            if(original==null || !current.candidates().contains(request.original()) || item.row().amount()==null || item.row().amount()>=0
                    || item.row().amount()==Long.MIN_VALUE || original.row().amount()==null || original.row().amount() < -item.row().amount())
                throw ReceiptService.bad("취소금액 이상인 연결 후보 원거래를 선택해 주세요. 세액 검증은 연결 후 별도로 수행합니다.");
        }
        var state=read();var values=new LinkedHashMap<>(state.decisions());var history=new ArrayList<>(state.history());
        var value=new Decision("LINK".equals(request.action())?request.original():"",request.action(),Instant.now().toString(),UUID.randomUUID().toString());
        history.add(new Change(request.member(),values.put(request.member(),value),value));save(new State(values,history));
    }
    void removeDocument(String id) throws IOException {
        var state=read();var values=new LinkedHashMap<>(state.decisions());String prefix=id+"/";
        values.entrySet().removeIf(entry->entry.getKey().startsWith(prefix)||entry.getValue().original().startsWith(prefix));
        if(values.size()!=state.decisions().size())save(new State(values,state.history()));
    }
}
