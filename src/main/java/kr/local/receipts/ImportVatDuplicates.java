package kr.local.receipts;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.text.Normalizer;
import java.time.Instant;
import java.util.*;
import tools.jackson.databind.ObjectMapper;

/** Source rows and existing reviews are immutable; only provisional VAT totals are adjusted. */
final class ImportVatDuplicates {
    public record Review(String groupId,String status,String label,String version,List<String> members,
            Long baseVat,Long effectiveVat,Long excludedVat,Long heldVat,boolean needsReview,String reason,String decidedAt) {}
    public record Request(String groupId,String action,String expectedVersion) {}
    public record Decision(String action,String revision,String decidedAt) {}
    public record Change(String groupId,Decision before,Decision after) {}
    public record State(Map<String,Decision> decisions,List<Change> history) {
        public State {decisions=decisions==null?Map.of():decisions;history=history==null?List.of():history;}
    }
    private record Item(String member,ImportAnalysis.Document doc,ImportAnalysis.Transaction row,Long base) {}
    private final ObjectMapper json;
    private final Path root;
    ImportVatDuplicates(ObjectMapper json,String data) throws IOException {
        this.json=json;root=Path.of(data).resolve("import-vat-duplicates");Files.createDirectories(root);
    }
    private State read() throws IOException {
        var path=root.resolve("state.json");return Files.exists(path)?json.readValue(Files.readString(path),State.class):new State(Map.of(),List.of());
    }
    private void save(State state) throws IOException {
        var temp=Files.createTempFile(root,"vat-",".tmp");
        try{Files.writeString(temp,json.writeValueAsString(state));Files.move(temp,root.resolve("state.json"),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);}
        finally{Files.deleteIfExists(temp);}
    }
    static String member(ImportAnalysis.Document doc,ImportAnalysis.Transaction row){return doc.file().id()+"/"+row.annotationKey();}
    static Review review(ImportAnalysis.Document doc,ImportAnalysis.Transaction row){return doc.vatDuplicateReviews().get(row.annotationKey());}
    static Long effective(ImportAnalysis.Document doc,ImportAnalysis.Transaction row,Long base){var info=review(doc,row);return info==null?base:info.effectiveVat();}
    private static String normal(String text){return Normalizer.normalize(Objects.toString(text,""),Normalizer.Form.NFKC).replaceAll("\\s+","").toLowerCase(Locale.ROOT);}
    private static String number(ImportAnalysis.Transaction row){String n=normal(row.businessNumber()).replace("-","");return ReceiptMetadataParser.validBusinessNumber(n)?n:"";}
    private static String hash(String value){try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));}catch(NoSuchAlgorithmException error){throw new IllegalStateException(error);}}
    private static Long base(ImportAnalysis.Document doc,ImportAnalysis.Transaction row,Map<String,ImportAnalysis.CardReview> taxes){
        if(doc.file().kind()==ImportFiles.Kind.TAX_INVOICE)return ImportInvoiceVat.evaluate(doc,row).candidateVat();
        var tax=taxes.get(row.page()+"/"+row.line()+"/"+Objects.toString(row.sheet(),""));
        return ImportCardCancellations.effective(doc,row,tax);
    }
    private static boolean eligible(ImportAnalysis.Document doc,ImportAnalysis.Transaction row){
        if(!ImportTransactionDuplicates.included(doc,row)||row.amount()==null||row.amount()<=0||!"KRW".equals(row.currency()))return false;
        try{java.time.LocalDate.parse(row.date());}catch(RuntimeException error){return false;}
        if(doc.file().kind()==ImportFiles.Kind.CARD_PDF)return !ImportCardCancellations.cancellation(row);
        return doc.file().kind()==ImportFiles.Kind.TAX_INVOICE&&"매입".equals(row.type())&&Objects.toString(row.originalReference(),"").isBlank();
    }
    private static final class Union {
        final Map<String,String> parents=new HashMap<>();
        String find(String key){parents.putIfAbsent(key,key);String root=key;while(!parents.get(root).equals(root))root=parents.get(root);while(!parents.get(key).equals(key)){String next=parents.get(key);parents.put(key,root);key=next;}return root;}
        void join(String a,String b){String x=find(a),y=find(b);if(!x.equals(y))parents.put(y,x);}
    }
    // Each shared identity is indexed. No comparison of every uploaded row against every other row.
    private static void connect(List<Item> items,Union union){
        var cards=items.stream().filter(x->x.doc().file().kind()==ImportFiles.Kind.CARD_PDF).toList();
        var invoices=items.stream().filter(x->x.doc().file().kind()==ImportFiles.Kind.TAX_INVOICE).toList();
        if(cards.isEmpty()||invoices.isEmpty())return;
        String card=cards.get(0).member(),invoice=invoices.get(0).member();
        for(var item:cards)union.join(item.member(),invoice);
        for(var item:invoices)union.join(card,item.member());
    }
    List<ImportAnalysis.Document> apply(List<ImportAnalysis.Document> documents) throws IOException {
        var state=read();var items=new LinkedHashMap<String,Item>();var buckets=new LinkedHashMap<String,List<Item>>();
        var bases=new HashMap<String,Long>();var versions=new HashMap<String,String>();
        for(var doc:documents){
            if(doc.file().kind()!=ImportFiles.Kind.CARD_PDF&&doc.file().kind()!=ImportFiles.Kind.TAX_INVOICE)continue;
            var taxes=new HashMap<String,ImportAnalysis.CardReview>();
            for(var tax:doc.analysis().cardReviews())taxes.put(tax.page()+"/"+tax.line()+"/"+Objects.toString(tax.sheet(),""),tax);
            for(var row:doc.analysis().rows())bases.put(member(doc,row),base(doc,row,taxes));
            versions.put(doc.file().id(),hash(json.writeValueAsString(List.of(doc.analysis(),doc.annotations(),doc.cancellationReviews(),doc.duplicateReviews()))));
        }
        for(var doc:documents)for(var row:doc.analysis().rows())if(eligible(doc,row)){
            var item=new Item(member(doc,row),doc,row,bases.get(member(doc,row)));items.put(item.member(),item);
            buckets.computeIfAbsent(row.date()+"/"+row.amount()+"/"+row.currency(),ignored->new ArrayList<>()).add(item);
        }
        var union=new Union();
        for(var bucket:buckets.values()){
            var numbers=new HashMap<String,List<Item>>();var names=new HashMap<String,List<Item>>();
            for(var item:bucket){String n=number(item.row()),name=normal(item.row().party());
                if(!n.isEmpty())numbers.computeIfAbsent(n,ignored->new ArrayList<>()).add(item);
                if(!name.isEmpty())names.computeIfAbsent(name,ignored->new ArrayList<>()).add(item);
            }
            for(var group:numbers.values())connect(group,union);
            for(var group:names.values()){
                // Names are a fallback only when at least one side lacks a valid business number.
                var missingCards=group.stream().filter(x->number(x.row()).isEmpty()&&x.doc().file().kind()==ImportFiles.Kind.CARD_PDF).toList();
                var missingInvoices=group.stream().filter(x->number(x.row()).isEmpty()&&x.doc().file().kind()==ImportFiles.Kind.TAX_INVOICE).toList();
                if(!missingCards.isEmpty()){
                    var linked=new ArrayList<>(missingCards);linked.addAll(group.stream().filter(x->x.doc().file().kind()==ImportFiles.Kind.TAX_INVOICE).toList());connect(linked,union);
                }
                if(!missingInvoices.isEmpty()){
                    var linked=new ArrayList<>(missingInvoices);linked.addAll(group.stream().filter(x->x.doc().file().kind()==ImportFiles.Kind.CARD_PDF).toList());connect(linked,union);
                }
            }
        }
        var groups=new LinkedHashMap<String,List<Item>>();
        for(var item:items.values())groups.computeIfAbsent(union.find(item.member()),ignored->new ArrayList<>()).add(item);
        var results=new HashMap<String,Map<String,Review>>();
        // Cancellation adjustments belong to the original card: suppress or retain both together.
        var children=new HashMap<String,List<Item>>();
        for(var doc:documents)if(doc.file().kind()==ImportFiles.Kind.CARD_PDF)for(var row:doc.analysis().rows()){
            var cancel=ImportCardCancellations.review(doc,row);
            if(ImportTransactionDuplicates.included(doc,row)&&cancel!=null&&"CANCELLATION".equals(cancel.role())&&!cancel.original().isBlank())
                children.computeIfAbsent(cancel.original(),ignored->new ArrayList<>()).add(new Item(member(doc,row),doc,row,bases.get(member(doc,row))));
        }
        for(var initial:groups.values()){
            if(initial.stream().map(x->x.doc().file().kind()).distinct().count()<2)continue;
            var group=new ArrayList<>(initial);
            for(var item:initial)group.addAll(children.getOrDefault(item.member(),List.of()));
            group.sort(Comparator.comparing((Item x)->Objects.toString(x.doc().file().uploadedAt(),"")).thenComparing(Item::member));
            var members=group.stream().map(Item::member).sorted().toList();String id=hash(String.join("|",members));
            var decision=state.decisions().get(id);String action=decision==null?"PENDING":decision.action();
            var material=new StringBuilder(id).append(decision==null?"":decision.revision());
            for(var item:group)material.append(versions.get(item.doc().file().id()));
            String version=hash(material.toString());
            boolean oneToOne=initial.size()==2;
            boolean cancellation=initial.stream().anyMatch(x->ImportCardCancellations.review(x.doc(),x.row())!=null);
            var supplies=initial.stream().map(x->x.row().effectiveSupply()).filter(Objects::nonNull).distinct().toList();
            var taxes=initial.stream().map(x->x.row().effectiveVat()).filter(Objects::nonNull).distinct().toList();
            var purposes=initial.stream().map(x->x.doc().annotations().get(x.row().annotationKey())).filter(Objects::nonNull).map(x->x.purpose()+"/"+x.businessRelation()).distinct().toList();
            boolean blocked=initial.stream().map(x->x.doc().annotations().get(x.row().annotationKey())).filter(Objects::nonNull)
                    .anyMatch(x->"개인용".equals(x.businessRelation())||"거래처 식사·접대".equals(x.purpose()));
            boolean conflict=supplies.size()>1||taxes.size()>1||purposes.size()>1||blocked;
            var baseline=initial.stream().min(Comparator.comparing((Item x)->Objects.toString(x.doc().file().uploadedAt(),"")).thenComparing(Item::member)).orElseThrow();
            Item winner=baseline;
            boolean holdAll=!"SEPARATE".equals(action)&&conflict;
            if("SAME".equals(action)){
                holdAll|=!oneToOne||cancellation;
                winner=initial.stream().filter(x->x.doc().file().kind()==ImportFiles.Kind.TAX_INVOICE&&x.base()!=null&&x.base()>0).findFirst()
                        .orElseGet(()->initial.stream().filter(x->x.base()!=null&&x.base()>0).findFirst().orElse(baseline));
            }
            boolean unresolved=!"SEPARATE".equals(action)&&(!"SAME".equals(action)||holdAll||winner.base()==null);
            String reason="거래일·원화 합계금액이 같고, 양쪽 사업자번호가 일치하거나 번호 미기재 자료의 거래처명이 같은 후보입니다. 날짜가 다른 결제·월 합산·분할 결제는 자동 대조 범위 밖입니다. ";
            if("SEPARATE".equals(action))reason+="별개 거래로 확인하여 각 자료의 기존 공제 검토 결과를 유지합니다.";
            else if(holdAll)reason+="세액·공급가액·사용 목적의 불일치, 공제 제외 목적 또는 취소 연결이 있어 공제 후보를 보류합니다. 원본·사용 목적·취소 내역을 확인해 주세요.";
            else if("SAME".equals(action))reason+="같은 거래로 확인했습니다. 공제 조건을 통과한 세금계산서를 우선하여 한 증빙에서만 반영합니다. 후보가 없는 증빙을 공제 가능으로 바꾸지는 않습니다.";
            else reason+="확인 전에는 먼저 등록된 자료의 기존 공제 후보만 유지하고 추가 자료의 공제 후보는 보류합니다.";
            String label=switch(action){case "SAME"->holdAll?"같은 거래 · 추가 검토":"같은 거래 · 한 번 반영";case "SEPARATE"->"별개 거래 · 각각 반영";case "LATER"->"나중에 확인 · 추가 공제 보류";default->"중복 공제 의심 · 추가 공제 보류";};
            var winnerFamily=new HashSet<String>();winnerFamily.add(winner.member());
            for(var child:children.getOrDefault(winner.member(),List.of()))winnerFamily.add(child.member());
            for(var item:group){
                // For an ambiguous many-to-many group, retain all rows on the previously represented source side.
                boolean selected="SAME".equals(action)?winnerFamily.contains(item.member()):item.doc().file().kind()==baseline.doc().file().kind();
                boolean keep="SEPARATE".equals(action)||!holdAll&&selected;
                Long effective=keep?item.base():item.base()==null?null:0L;
                Long excluded=!keep&&"SAME".equals(action)&&!unresolved?item.base():null;
                Long held=!keep&&unresolved?item.base():null;
                var review=new Review(id,action,label,version,item.member().equals(group.get(0).member())?members:List.of(),item.base(),effective,excluded,held,unresolved,reason,decision==null?"":decision.decidedAt());
                results.computeIfAbsent(item.doc().file().id(),ignored->new LinkedHashMap<>()).put(item.row().annotationKey(),review);
            }
        }
        var output=new ArrayList<ImportAnalysis.Document>();
        for(var doc:documents)output.add(new ImportAnalysis.Document(doc.file(),doc.analysis(),doc.annotations(),doc.duplicateReviews(),doc.cancellationReviews(),results.getOrDefault(doc.file().id(),Map.of()),doc.currencySetting()));
        return List.copyOf(output);
    }
    void decide(List<ImportAnalysis.Document> documents,Request request) throws IOException {
        if(request==null||!Set.of("SAME","SEPARATE","LATER").contains(Objects.toString(request.action(),"")))throw ReceiptService.bad("같은 거래·별개 거래·나중에 확인 중 선택해 주세요.");
        var info=documents.stream().flatMap(x->x.vatDuplicateReviews().values().stream()).filter(x->x.groupId().equals(request.groupId())&&!x.members().isEmpty()).findFirst().orElse(null);
        if(info==null||!info.version().equals(request.expectedVersion()))throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.CONFLICT,"자료가 변경되었습니다. 중복 검토를 새로고침한 뒤 다시 확인해 주세요.");
        // Multiple cards/invoices can represent split/monthly settlements. Never declare all of them one purchase.
        if("SAME".equals(request.action())){
            var selected=new HashSet<>(info.members());
            long positive=documents.stream().flatMap(doc->doc.analysis().rows().stream().filter(row->selected.contains(member(doc,row))&&row.amount()!=null&&row.amount()>0)).count();
            if(positive!=2)throw ReceiptService.bad("여러 카드·세금계산서가 겹친 후보는 한 거래로 자동 조정하지 않습니다. 별개 거래 또는 나중에 확인으로 남겨 주세요.");
        }
        var state=read();var decisions=new LinkedHashMap<>(state.decisions());var history=new ArrayList<>(state.history());
        var next=new Decision(request.action(),UUID.randomUUID().toString(),Instant.now().toString());
        history.add(new Change(info.groupId(),decisions.put(info.groupId(),next),next));save(new State(decisions,history));
    }
}
