package kr.local.receipts;

import java.io.*;
import java.nio.file.*;
import java.security.*;
import java.time.Instant;
import java.util.*;
import javax.imageio.ImageIO;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.rendering.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;
import tools.jackson.databind.ObjectMapper;

/** Receipt pages are evidence only. No receipt amount is added to the ledger or VAT totals. */
@Service
public class ImportReceiptLinks {
    public record Page(String key,String fileId,int page,String name,String date,String time,String party,
            Long amount,String approval,String text,String message,String readAt,boolean uncertain) {}
    public record Card(String member,String date,String time,String party,Long amount,String approval,String file,String location,String currency) {}
    public record Link(Page receipt,String status,String reason,String member,List<String> candidates) {}
    public record View(List<Link> receipts,List<Card> cards,String version) {}
    public record Request(String receipt,String member,String action,String expectedVersion) {}
    public record Decision(String member,String action,String savedAt) {}
    public record Picture(String key,String label,byte[] bytes) {}
    public record Stored(List<Page> pages) {}
    public record State(Map<String,Decision> decisions) {}
    private final ImportFiles files;
    private final ImportAnalysis analysis;
    private final ReceiptAnalyzer analyzer;
    private final ObjectMapper json;
    private final Path root;

    public ImportReceiptLinks(ImportFiles files,ImportAnalysis analysis,ReceiptAnalyzer analyzer,ObjectMapper json,
            @Value("${app.data-dir}") String data) throws IOException {
        this.files=files;this.analysis=analysis;this.analyzer=analyzer;this.json=json;
        root=Path.of(data).resolve("import-receipt-links").toAbsolutePath().normalize();Files.createDirectories(root);
    }
    static String member(ImportAnalysis.Document doc,ImportAnalysis.Transaction row) {
        return doc.file().id()+"/"+row.annotationKey();
    }
    private static String text(String value){return Objects.toString(value,"");}
    private static String approval(String value){return text(value).replaceAll("[\\s-]","").toUpperCase(Locale.ROOT);}
    private static String matchKey(String date,Long amount){return text(date)+"/"+amount;}
    private ImportFiles.Entry receiptFile(String id) throws IOException {
        var file=files.get(id);
        if(file.kind()!=ImportFiles.Kind.RECEIPT_PHOTO)throw ReceiptService.bad("영수증 사진·PDF 자료를 선택해 주세요.");
        return file;
    }
    private static int count(ImportFiles.Entry file){return Math.max(1,file.pages());}
    private static void checkPage(ImportFiles.Entry file,int page){
        if(page<1||page>count(file))throw ReceiptService.bad("영수증 페이지를 확인해 주세요.");
    }
    private Path imagePath(String id,int page){return root.resolve(id+"-"+page+".png");}
    private Path metadata(String id){return root.resolve(id+".json");}
    private void atomic(Path target,Object value) throws IOException {
        Path tmp=Files.createTempFile(root,"pending-",".tmp");
        try{Files.writeString(tmp,json.writeValueAsString(value));Files.move(tmp,target,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);}
        finally{Files.deleteIfExists(tmp);}
    }
    private Map<String,Decision> decisions() throws IOException {
        Path p=root.resolve("decisions.json");
        if(!Files.exists(p))return new TreeMap<>();
        return new TreeMap<>(json.readValue(Files.readString(p),State.class).decisions());
    }
    private Page pending(ImportFiles.Entry file,int page){
        return new Page(file.id()+"/"+page,file.id(),page,file.name(),"","","",null,"","","영수증 읽기를 실행해 주세요.","",false);
    }
    private List<Page> pages() throws IOException {
        var result=new ArrayList<Page>();
        for(var file:files.list())if(file.kind()==ImportFiles.Kind.RECEIPT_PHOTO){
            Map<Integer,Page> stored=new HashMap<>();
            if(Files.exists(metadata(file.id())))for(var p:json.readValue(Files.readString(metadata(file.id())),Stored.class).pages())stored.put(p.page(),p);
            for(int n=1;n<=count(file);n++)result.add(stored.getOrDefault(n,pending(file,n)));
        }
        return result;
    }
    public synchronized View list() throws IOException {return view(analysis.list());}
    private View view(List<ImportAnalysis.Document> documents) throws IOException {
        var cards=new ArrayList<Card>();
        for(var doc:documents)if(doc.file().kind()==ImportFiles.Kind.CARD_PDF)for(var row:doc.analysis().rows())
            if(ImportTransactionDuplicates.included(doc,row)&&!ImportCardCancellations.cancellation(row))
                cards.add(new Card(member(doc,row),row.date(),row.time(),row.party(),row.amount(),row.reference(),doc.file().name(),
                        (text(row.sheet()).isBlank()?row.page()+"쪽":row.sheet())+" / "+row.line()+"행",row.currency()));
        cards.sort(Comparator.comparing((Card c)->text(c.date())).thenComparing(Card::member));
        var pages=pages();var decisions=decisions();
        var matched=match(pages,cards,decisions,json);boolean changed=false;
        // Remember automatic targets too: deleting/replacing a row must not silently move its evidence.
        for(var link:matched.receipts())if("AUTO".equals(link.status())&&!decisions.containsKey(link.receipt().key())){
            decisions.put(link.receipt().key(),new Decision(link.member(),"AUTO_LINK",Instant.now().toString()));changed=true;
        }
        if(changed){atomic(root.resolve("decisions.json"),new State(decisions));return match(pages,cards,decisions,json);}
        return matched;
    }
    /** Indexed by date/amount; times and merchant spelling never force an arbitrary first match. */
    static View match(List<Page> pages,List<Card> cards,Map<String,Decision> decisions,ObjectMapper json) {
        var byMember=new HashMap<String,Card>();var index=new HashMap<String,List<Card>>();
        for(var card:cards){byMember.put(card.member(),card);
            if("KRW".equals(card.currency())&&card.amount()!=null&&card.amount()>0&&!text(card.date()).isBlank())
                index.computeIfAbsent(matchKey(card.date(),card.amount()),ignored->new ArrayList<>()).add(card);
        }
        var links=new ArrayList<Link>();
        for(var page:pages){
            var possible=index.getOrDefault(matchKey(page.date(),page.amount()),List.of());
            var candidates=possible.stream().map(Card::member).toList();
            Decision decision=decisions.get(page.key());
            if(decision!=null&&!"AUTO_LINK".equals(decision.action())){
                if("NONE".equals(decision.action()))links.add(new Link(page,"UNLINKED","직접 연결을 해제했습니다. 자동 연결 재검토 또는 거래 선택이 가능합니다.","",candidates));
                else if(!byMember.containsKey(decision.member()))links.add(new Link(page,"STALE","연결했던 카드 행이 삭제·재분석·중복 보류되어 연결을 다시 확인해야 합니다.","",candidates));
                else links.add(new Link(page,"MANUAL","사용자가 직접 확인한 연결입니다.",decision.member(),candidates));
                continue;
            }
            if(page.readAt().isBlank()){links.add(new Link(page,"PENDING",page.message(),"",candidates));continue;}
            if(page.uncertain()){links.add(new Link(page,"REVIEW","인식 결과가 없거나 금액·날짜 근거가 불확실합니다. 원본을 보고 거래를 직접 선택해 주세요.","",candidates));continue;}
            if(possible.size()==1){
                var card=possible.get(0);
                if(!approval(page.approval()).isBlank()&&!approval(card.approval()).isBlank()&&!approval(page.approval()).equals(approval(card.approval())))
                    links.add(new Link(page,"REVIEW","날짜·금액은 같지만 승인번호가 다릅니다. 원본을 확인해 주세요.","",candidates));
                else links.add(new Link(page,"AUTO","날짜·금액이 일치하는 카드 거래가 한 건입니다. 사진과 카드 행을 확인해 주세요.",card.member(),candidates));
            }else links.add(new Link(page,possible.isEmpty()?"UNMATCHED":"REVIEW",possible.isEmpty()?"날짜·금액이 같은 카드 거래가 없습니다. 직접 거래를 선택할 수 있습니다.":"같은 날짜·금액의 거래가 여러 건입니다. 연결할 거래를 선택해 주세요.","",candidates));
            if(decision!=null&&"AUTO_LINK".equals(decision.action())&&!decision.member().equals(links.get(links.size()-1).member()))
                links.set(links.size()-1,new Link(page,"STALE","이전 자동 연결의 카드 행 또는 비교 결과가 변경되었습니다. 자동 연결 재검토 또는 직접 선택으로 확인해 주세요.","",candidates));
        }
        String version;
        try{version=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(json.writeValueAsBytes(List.of(pages,cards,new TreeMap<>(decisions)))));}
        catch(Exception error){throw new IllegalStateException(error);}
        return new View(List.copyOf(links),List.copyOf(cards),version);
    }
    public synchronized View decide(Request request) throws IOException {
        var view=list();
        if(!Objects.equals(request.expectedVersion(),view.version()))throw new ResponseStatusException(HttpStatus.CONFLICT,"영수증 또는 카드 내역이 변경되었습니다. 새로고침 후 다시 선택해 주세요.");
        if(view.receipts().stream().noneMatch(link->link.receipt().key().equals(request.receipt())))throw ReceiptService.bad("등록된 영수증 페이지를 선택해 주세요.");
        var decisions=decisions();
        switch(text(request.action())){
            case "LINK" -> {
                if(view.cards().stream().noneMatch(card->card.member().equals(request.member())))throw ReceiptService.bad("현재 집계에 포함된 카드 거래를 선택해 주세요.");
                decisions.put(request.receipt(),new Decision(request.member(),"LINK",Instant.now().toString()));
            }
            case "NONE" -> decisions.put(request.receipt(),new Decision("","NONE",Instant.now().toString()));
            case "AUTO" -> decisions.remove(request.receipt());
            default -> throw ReceiptService.bad("연결 작업을 확인해 주세요.");
        }
        atomic(root.resolve("decisions.json"),new State(decisions));return list();
    }
    private void render(ImportFiles.Entry file,int page,org.apache.pdfbox.pdmodel.PDDocument pdf) throws Exception {
        java.awt.image.BufferedImage image;
        if(pdf!=null){
            var renderer=new PDFRenderer(pdf);renderer.setSubsamplingAllowed(true);
            var box=pdf.getPage(page-1).getCropBox();
            float dpi=(float)Math.min(150,2400*72/Math.max(box.getWidth(),box.getHeight()));
            image=renderer.renderImageWithDPI(page-1,dpi,ImageType.RGB);
        }else image=new ReceiptImages().normalize(Files.readAllBytes(files.original(file.id())));
        try{Path tmp=Files.createTempFile(root,"image-",".png");
            try{ImageIO.write(image,"png",tmp.toFile());Files.move(tmp,imagePath(file.id(),page),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);}
            finally{Files.deleteIfExists(tmp);}
        }finally{image.flush();}
    }
    public synchronized View analyze(String id) throws IOException {
        var file=receiptFile(id);var pages=new ArrayList<Page>();
        try(var pdf="application/pdf".equals(file.mediaType())?Loader.loadPDF(files.original(id).toFile()):null){
            for(int page=1;page<=count(file);page++){
                Page result;
                try{
                    render(file,page,pdf);
                    var a=analyzer.analyzeReceipt(imagePath(id,page),"");
                    // An approval-labelled date takes priority over a sale/print date, when unambiguous.
                    var approved=approvalDate(a.text());
                    boolean uncertain=a.amount()==null||a.date()==null||a.text().isBlank()
                            ||a.message().contains("총액 후보가 달라")||approved.size()>1;
                    result=new Page(id+"/"+page,id,page,file.name(),approved.size()==1?approved.iterator().next():text(a.date()),
                            text(a.receiptTime()),text(a.vendor()),a.amount(),text(a.approvalNumber()),text(a.text()),a.message(),Instant.now().toString(),uncertain);
                }catch(ResponseStatusException error){
                    // A model/process failure must not replace previously saved OCR and links with empty data.
                    throw error;
                }catch(Exception error){
                    result=new Page(id+"/"+page,id,page,file.name(),"","","",null,"","","이 페이지를 읽지 못했습니다. 다시 읽거나 원본을 보고 카드 거래를 직접 선택해 주세요.",Instant.now().toString(),true);
                }
                pages.add(result);
            }
        }
        atomic(metadata(id),new Stored(List.copyOf(pages)));return list();
    }
    static Set<String> approvalDate(String original){
        var dates=new LinkedHashSet<String>();
        String[] lines=text(original).split("\\R");
        for(int i=0;i<lines.length;i++)if(lines[i].replaceAll("\\s","").matches(".*승인(?:일시|일자|날짜).*")){
            String nearby=lines[i]+(i+1<lines.length?" "+lines[i+1]:"");
            var matcher=java.util.regex.Pattern.compile("(?<!\\d)(20\\d{2})[-./년 ]*([01]\\d)[-./월 ]*([0-3]\\d)(?!\\d)").matcher(nearby);
            while(matcher.find())try{dates.add(java.time.LocalDate.of(Integer.parseInt(matcher.group(1)),Integer.parseInt(matcher.group(2)),Integer.parseInt(matcher.group(3))).toString());}catch(java.time.DateTimeException ignored){}
        }
        return dates;
    }
    public synchronized byte[] image(String id,int page) throws IOException {
        var file=receiptFile(id);checkPage(file,page);Path path=imagePath(id,page);
        if(!Files.exists(path))try(var pdf="application/pdf".equals(file.mediaType())?Loader.loadPDF(files.original(id).toFile()):null){
            render(file,page,pdf);
        }catch(Exception error){throw ReceiptService.bad("영수증 미리보기를 만들지 못했습니다. 원본 파일을 확인해 주세요.");}
        return Files.readAllBytes(path);
    }
    public synchronized Map<String,List<Picture>> pictures(List<ImportAnalysis.Document> documents,String month) throws IOException {
        var eligible=new HashSet<String>();
        for(var doc:documents)if(doc.file().kind()==ImportFiles.Kind.CARD_PDF)for(var row:doc.analysis().rows())
            if(ImportWorkbook.included(row,month)&&ImportTransactionDuplicates.included(doc,row))eligible.add(member(doc,row));
        var result=new HashMap<String,List<Picture>>();
        for(var link:view(documents).receipts())if(!link.member().isBlank()&&eligible.contains(link.member())){
            var page=link.receipt();
            result.computeIfAbsent(link.member(),ignored->new ArrayList<>()).add(new Picture(page.key(),page.name()+" "+page.page()+"쪽",image(page.fileId(),page.page())));
        }
        return result;
    }
    public synchronized void removeReceipt(String id) throws IOException {
        // Only receipt cache files in this service's directory; uploaded originals are owned by ImportFiles.
        UUID.fromString(id);
        try(var paths=Files.list(root)){
            for(var path:paths.filter(p->p.getFileName().toString().equals(id+".json")||p.getFileName().toString().matches(java.util.regex.Pattern.quote(id)+"-[0-9]+\\.png")).toList())Files.deleteIfExists(path);
        }
        var decisions=decisions();decisions.keySet().removeIf(key->key.startsWith(id+"/"));atomic(root.resolve("decisions.json"),new State(decisions));
    }
}
