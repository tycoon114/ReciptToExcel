package kr.local.receipts;

import java.nio.file.Path;
import org.springframework.stereotype.Service;

/** A failed Paddle request is never silently converted to a Windows OCR result. */
@Service
public class SelectedReceiptOcr implements ReceiptOcr {
    private final WindowsOcr windows;
    private final PaddleOcr paddle;
    private final OcrSettings settings;
    public SelectedReceiptOcr(WindowsOcr windows,PaddleOcr paddle,OcrSettings settings){this.windows=windows;this.paddle=paddle;this.settings=settings;}
    /** 영역 인식은 날짜·총액 부족을 이유로 전체 영수증용 재시도를 수행하지 않습니다. */
    public WindowsOcr.Result readRegion(Path image){
        var selected=settings.current();
        return selected.engine().equals("WINDOWS")?windows.readNative(image):paddle.readRegion(image,selected);
    }
    @Override public WindowsOcr.Result read(Path image){
        var selected=settings.current();
        return selected.engine().equals("WINDOWS")?windows.read(image):paddle.read(image,selected);
    }
}
