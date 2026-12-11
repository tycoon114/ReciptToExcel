package kr.local.receipts;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/** One local worker per selected model; models stay in memory between receipts. */
@Service
public class PaddleOcr {
    private final ObjectMapper json;
    private final int timeoutSeconds;
    private Process process;
    private BufferedWriter requests;
    private BlockingQueue<String> replies;
    private Path script,log;
    private OcrSettings.Selection running;
    /** Distinguishes a time limit from model/configuration failures for optional retries. */
    static final class ReadTimeout extends org.springframework.web.server.ResponseStatusException {
        ReadTimeout(int seconds){super(org.springframework.http.HttpStatus.BAD_REQUEST,
                "PaddleOCR 제한 시간("+seconds+"초)을 초과했습니다. OCR 설정에서 Windows OCR로 바꾸거나 다시 시도해 주세요.");}
    }
    public PaddleOcr(ObjectMapper json,@Value("${app.paddle-timeout-seconds:180}") int timeoutSeconds){this.json=json;this.timeoutSeconds=timeoutSeconds;}

    public synchronized String check(OcrSettings.Selection s){
        var reply=request(Map.of("action","check"),s);
        return "PaddleOCR 실행 확인 완료 · "+s.detector()+" / korean_PP-OCRv5_mobile_rec · PaddlePaddle "+reply.path("version").asText();
    }
    public synchronized WindowsOcr.Result readRegion(Path image,OcrSettings.Selection s){return recognize(image,s);}
    public synchronized WindowsOcr.Result read(Path image,OcrSettings.Selection s){
        var first=recognize(image,s);
        var alternatives=new ArrayList<String>();
        String retryWarning="";
        var parsed=ReceiptTextParser.parse(first.text(),"");
        // No large contrast/deskew variants here: those cost minutes in the external comparison.
        if(first.text().isBlank()||parsed.amount()==null||parsed.date()==null||parsed.vendor().isBlank()) {
            var prep=new ReceiptOcrImages();
            // The worker caps the first read at 1800px; retry only the distinct 1000px input.
            for(int edge:new int[]{1000}) {
                Path temp=null;
                try {
                    var prepared=prep.resized(image,edge);temp=Files.createTempFile("receipt-paddle-",".png");
                    try{javax.imageio.ImageIO.write(prepared,"png",temp.toFile());}finally{prepared.flush();}
                    var other=recognize(temp,s);
                    if(!other.text().isBlank())alternatives.add(other.text());
                    var candidate=ReceiptTextParser.parse(other.text(),"");
                    if(candidate.amount()!=null&&candidate.date()!=null&&!candidate.vendor().isBlank())break;
                }catch(ReadTimeout e){
                    if(first.text().isBlank()&&alternatives.isEmpty())throw e;
                    retryWarning=" 추가 인식이 제한 시간을 초과해 먼저 읽은 결과를 유지했습니다. 원본을 확인해 주세요.";
                    break;
                }catch(org.springframework.web.server.ResponseStatusException e){throw e;}
                catch(Exception e){throw ReceiptService.bad("Paddle용 분석 이미지를 만들지 못했습니다.");}
                finally{if(temp!=null)try{Files.deleteIfExists(temp);}catch(IOException ignored){}}
            }
        }
        return new WindowsOcr.Result(first.text(),first.message()+(alternatives.isEmpty()?"":" 축소 이미지의 인식 후보도 비교했습니다.")+retryWarning,alternatives,first.rows());
    }
    protected WindowsOcr.Result recognize(Path image,OcrSettings.Selection s){
        var reply=request(Map.of("action","read","image",image.toAbsolutePath().toString()),s);
        var rows=new ArrayList<WindowsOcr.Row>();
        for(var row:reply.path("rows")) {
            var words=new ArrayList<WindowsOcr.Word>();
            for(var w:row.path("words"))words.add(new WindowsOcr.Word(w.path("text").asText(),w.path("left").asDouble(),w.path("top").asDouble(),w.path("right").asDouble(),w.path("bottom").asDouble()));
            rows.add(new WindowsOcr.Row(row.path("text").asText(),row.path("top").asDouble(),row.path("bottom").asDouble(),words));
        }
        return new WindowsOcr.Result(reply.path("text").asText(),"PaddleOCR · "+s.detector()+" / 한국어 모델. 날짜·금액·번호를 원본과 대조해 주세요.",List.of(),rows);
    }
    private JsonNode request(Map<String,String> request,OcrSettings.Selection s){
        OcrSettings.validatePaddle(s);
        try {
            if(process==null||!process.isAlive()||!s.equals(running)){stop();start(s);}
            requests.write(json.writeValueAsString(request));requests.newLine();requests.flush();
            String line=replies.poll(Math.max(1,timeoutSeconds),TimeUnit.SECONDS);
            if(line==null){stop();throw new ReadTimeout(timeoutSeconds);}
            var result=json.readTree(line);
            if(!result.path("ok").asBoolean()){
                String message=result.path("error").asText("Paddle 실행 프로세스가 종료됐습니다.");
                String diagnostic=tail();stop();
                throw ReceiptService.bad("PaddleOCR 실행 실패: "+message+diagnostic+" · Windows OCR로 자동 전환하지 않았습니다.");
            }
            return result;
        }catch(InterruptedException e){Thread.currentThread().interrupt();stop();throw ReceiptService.bad("PaddleOCR 분석이 중단되었습니다.");}
        catch(IOException e){String diagnostic=tail();stop();throw ReceiptService.bad("PaddleOCR 실행 환경을 확인해 주세요."+diagnostic);}
    }
    private void start(OcrSettings.Selection s) throws IOException {
        script=Files.createTempFile("receipt-paddle-worker-",".py");log=Files.createTempFile("receipt-paddle-worker-",".log");
        try(var resource=getClass().getResourceAsStream("/scripts/paddle-ocr-worker.py")){
            if(resource==null)throw new IOException("Missing Paddle worker");Files.copy(resource,script,StandardCopyOption.REPLACE_EXISTING);
        }
        ProcessBuilder builder=new ProcessBuilder(s.python(),"-I","-X","utf8","-u",script.toString(),"--cache",s.cache(),"--detector",s.detector());
        for(String key:List.of("PYTHONHOME","PYTHONPATH","VIRTUAL_ENV","CONDA_PREFIX"))builder.environment().remove(key);
        process=builder.redirectError(log.toFile()).start();
        requests=new BufferedWriter(new OutputStreamWriter(process.getOutputStream(),StandardCharsets.UTF_8));
        var queue=new LinkedBlockingQueue<String>();replies=queue;Process worker=process;
        Thread reader=new Thread(()->{
            try(var lines=new BufferedReader(new InputStreamReader(worker.getInputStream(),StandardCharsets.UTF_8))){
                String line;while((line=lines.readLine())!=null)if(line.startsWith("RECEIPT_OCR:"))queue.offer(line.substring("RECEIPT_OCR:".length()));
            }catch(IOException ignored){}
            finally{queue.offer("{\"ok\":false,\"error\":\"Paddle 작업 프로세스가 종료되었습니다\"}");}
        },"paddle-ocr-output");reader.setDaemon(true);reader.start();running=s;
    }
    private String tail(){
        if(log==null)return "";
        try{String value=Files.readString(log,StandardCharsets.UTF_8).trim();return value.isBlank()?"":" · "+value.substring(Math.max(0,value.length()-700));}
        catch(IOException e){return "";}
    }
    @jakarta.annotation.PreDestroy
    public synchronized void stop(){
        if(process!=null){process.descendants().forEach(ProcessHandle::destroyForcibly);process.destroyForcibly();}
        if(requests!=null)try{requests.close();}catch(IOException ignored){}
        for(Path file:new Path[]{script,log})if(file!=null)try{Files.deleteIfExists(file);}catch(IOException ignored){}
        process=null;requests=null;running=null;script=null;log=null;
    }
}
