package kr.local.receipts;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/** Local experiment settings. Model installation/download is deliberately not performed. */
@Service
public class OcrSettings {
    public record Selection(String engine, String detector, String python, String cache) {}
    private final Path file;
    private volatile Selection current;
    private Path bundle;
    private String bundleMessage="";
    @org.springframework.beans.factory.annotation.Autowired
    public OcrSettings(@Value("${app.data-dir:data}") String dataDir,
            @Value("${app.ocr-engine:WINDOWS}") String engine,
            @Value("${app.paddle-detector:PP-OCRv5_mobile_det}") String detector,
            @Value("${app.paddle-python:}") String python,
            @Value("${app.paddle-cache:}") String cache,
            @Value("${app.ocr-bundle:}") String bundlePath) throws IOException {
        this(Path.of(dataDir).resolve("ocr-settings.properties"),new Selection(engine,detector,python,cache));
        if(!bundlePath.isBlank()) {
            bundle=Path.of(bundlePath).toAbsolutePath().normalize();
            String modelCache=bundle.resolve("models").toString();
            try {
                Path prepLog=Files.createTempFile("receipt-model-cache-", ".log");
                try {
                    Process p=new ProcessBuilder(bundle.resolve("python/python.exe").toString(),"-I","-X","utf8",
                            bundle.resolve("prepare-model-cache.py").toString()).redirectError(prepLog.toFile()).start();
                    if(!p.waitFor(60,java.util.concurrent.TimeUnit.SECONDS)){p.destroyForcibly();throw new IOException("Model cache preparation timed out");}
                    String output=new String(p.getInputStream().readAllBytes(),StandardCharsets.UTF_8).trim();
                    if(p.exitValue()!=0||output.isBlank())throw new IOException(Files.readString(prepLog));
                    modelCache=output;bundleMessage="동봉된 Python·경량 검출 모델·한국어 인식 모델을 사용합니다. 별도 설치가 필요하지 않습니다.";
                }finally{Files.deleteIfExists(prepLog);}
            }catch(Exception e){
                bundleMessage="동봉된 Paddle 환경 준비에 실패했습니다. ZIP 전체를 다시 풀고 Paddle 실행 확인을 눌러 주세요. "+e.getMessage();
                if(e instanceof InterruptedException)Thread.currentThread().interrupt();
            }
            current=new Selection(current.engine(),"PP-OCRv5_mobile_det",bundle.resolve("python/python.exe").toString(),modelCache);
        }
    }
    OcrSettings(Path file,Selection initial) throws IOException {
        this.file=file;
        var p=new Properties();
        if(Files.exists(file))try(var reader=Files.newBufferedReader(file,StandardCharsets.UTF_8)){p.load(reader);}
        current=normalize(new Selection(p.getProperty("engine",initial.engine()),p.getProperty("detector",initial.detector()),
                p.getProperty("python",initial.python()),p.getProperty("cache",initial.cache())));
    }
    public Selection current(){return current;}
    public boolean bundled(){return bundle!=null;}
    public String bundleMessage(){return bundleMessage;}
    public Selection forUse(Selection value){
        Selection n=normalize(value);
        if(bundle==null)return n;
        if(!n.detector().equals("PP-OCRv5_mobile_det"))throw ReceiptService.bad("이 배포판에는 경량 검출 모델만 포함되어 있습니다.");
        return new Selection(n.engine(),n.detector(),current.python(),current.cache());
    }
    static Selection normalize(Selection value) {
        if(value==null)throw ReceiptService.bad("OCR 설정을 확인해 주세요.");
        String engine=clean(value.engine()),detector=clean(value.detector());
        if(!Set.of("WINDOWS","PADDLE").contains(engine))throw ReceiptService.bad("OCR 엔진을 선택해 주세요.");
        if(!Set.of("PP-OCRv5_server_det","PP-OCRv5_mobile_det").contains(detector))throw ReceiptService.bad("검출 모델을 확인해 주세요.");
        return new Selection(engine,detector,clean(value.python()),clean(value.cache()));
    }
    private static String clean(String s){return s==null?"":s.trim();}
    static void validatePaddle(Selection s) {
        try {
            Path python=Path.of(s.python());
            if(s.python().isBlank()||!python.isAbsolute()||!Files.isRegularFile(python)
                    ||!python.getFileName().toString().toLowerCase(Locale.ROOT).matches("python(?:[0-9.]*)?(?:\\.exe)?"))
                throw ReceiptService.bad("설치된 Paddle 환경의 python.exe 경로를 확인해 주세요.");
            Path cache=Path.of(s.cache());
            if(s.cache().isBlank()||!cache.isAbsolute()||s.cache().chars().anyMatch(c->c>127))
                throw ReceiptService.bad("모델 캐시는 한글이 없는 절대 경로를 지정해 주세요.");
            for(String model:List.of(s.detector(),"korean_PP-OCRv5_mobile_rec"))
                for(String name:List.of("inference.json","inference.pdiparams","inference.yml")) {
                    Path part=cache.resolve("official_models").resolve(model).resolve(name);
                    try {
                        var attributes=Files.readAttributes(part,java.nio.file.attribute.BasicFileAttributes.class);
                        if(!attributes.isRegularFile()||attributes.size()==0)
                            throw ReceiptService.bad("모델 파일이 비어 있거나 올바른 파일이 아닙니다: "+model+" / "+name);
                        try(var input=Files.newInputStream(part)){input.read();}
                    }catch(AccessDeniedException e){
                        throw ReceiptService.bad("모델 파일 접근이 거부되었습니다: "+part+". 설치 누락이 아니라 폴더 접근 문제입니다.");
                    }catch(NoSuchFileException e){
                        throw ReceiptService.bad("설치된 모델 파일이 없습니다: "+model+" / "+name+". 모델을 자동 다운로드하지 않습니다.");
                    }
                }
        }catch(InvalidPathException|IOException e){throw ReceiptService.bad("Paddle 실행 환경·모델 경로를 확인해 주세요.");}
    }
    public synchronized void save(Selection value) {
        Selection next=forUse(value);
        if(next.engine().equals("PADDLE"))validatePaddle(next);
        Path tmp=null;
        try {
            Path parent=file.toAbsolutePath().getParent();Files.createDirectories(parent);
            tmp=Files.createTempFile(parent,"ocr-settings-",".tmp");
            var p=new Properties();p.setProperty("engine",next.engine());p.setProperty("detector",next.detector());p.setProperty("python",next.python());p.setProperty("cache",next.cache());
            try(var writer=Files.newBufferedWriter(tmp,StandardCharsets.UTF_8)){p.store(writer,"Local OCR selection");}
            try{Files.move(tmp,file,StandardCopyOption.REPLACE_EXISTING,StandardCopyOption.ATOMIC_MOVE);}
            catch(AtomicMoveNotSupportedException e){Files.move(tmp,file,StandardCopyOption.REPLACE_EXISTING);}
            current=next;
        }catch(IOException e){throw ReceiptService.bad("OCR 설정을 저장하지 못했습니다. 기존 설정을 유지합니다.");}
        finally{if(tmp!=null)try{Files.deleteIfExists(tmp);}catch(IOException ignored){}}
    }
}
