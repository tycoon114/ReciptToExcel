package kr.local.receipts;

import java.util.Map;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/ocr-settings")
public class OcrSettingsController {
    private final OcrSettings settings;
    private final PaddleOcr paddle;
    public OcrSettingsController(OcrSettings settings,PaddleOcr paddle){this.settings=settings;this.paddle=paddle;}
    @GetMapping public OcrSettings.Selection status(){return settings.current();}
    @PostMapping public OcrSettings.Selection save(@RequestBody OcrSettings.Selection input){settings.save(input);paddle.stop();return status();}
    @PostMapping("/test") public Map<String,String> test(@RequestBody OcrSettings.Selection input){
        var value=OcrSettings.normalize(input);
        if(!value.engine().equals("PADDLE"))throw ReceiptService.bad("PaddleOCR을 선택한 뒤 실행 확인을 눌러 주세요.");
        return Map.of("message",paddle.check(value)+" · 입력한 설정은 저장 버튼을 눌러야 적용됩니다.");
    }
}
