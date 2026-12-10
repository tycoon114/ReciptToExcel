package kr.local.receipts;

import java.util.Map;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/ocr-settings")
public class OcrSettingsController {
    private final OcrSettings settings;
    private final PaddleOcr paddle;
    public OcrSettingsController(OcrSettings settings,PaddleOcr paddle){this.settings=settings;this.paddle=paddle;}
    @GetMapping public Map<String,Object> status(){
        var s=settings.current();return Map.of("engine",s.engine(),"detector",s.detector(),"python",s.python(),"cache",s.cache(),
                "bundled",settings.bundled(),"bundleMessage",settings.bundleMessage());
    }
    @PostMapping public Map<String,Object> save(@RequestBody OcrSettings.Selection input){var next=settings.forUse(input); if(next.engine().equals("PADDLE"))paddle.check(next); settings.save(next);if(!next.engine().equals("PADDLE"))paddle.stop();return status();}
    @PostMapping("/test") public Map<String,String> test(@RequestBody OcrSettings.Selection input){
        var value=settings.forUse(input);
        if(!value.engine().equals("PADDLE"))throw ReceiptService.bad("PaddleOCR을 선택한 뒤 실행 확인을 눌러 주세요.");
        return Map.of("message",paddle.check(value)+" · 입력한 설정은 저장 버튼을 눌러야 적용됩니다.");
    }
}
