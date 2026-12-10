package kr.local.receipts;

import static org.junit.jupiter.api.Assertions.*;
import java.awt.image.BufferedImage;
import java.nio.file.*;
import java.util.List;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;

/** No Python or OCR models needed in CI: preserve the actual first result on an optional timeout. */
class PaddleOcrRetryTest {
    @TempDir Path temp;
    private OcrSettings.Selection selected(){return new OcrSettings.Selection("PADDLE","PP-OCRv5_mobile_det","unused","");}
    private Path image() throws Exception {
        Path path=temp.resolve("receipt.png");var photo=new BufferedImage(100,200,BufferedImage.TYPE_INT_RGB);
        try{ImageIO.write(photo,"png",path.toFile());}finally{photo.flush();}return path;
    }
    @Test void optionalTimeoutKeepsFirstTextAndCoordinatesWithoutAnotherRetry() throws Exception {
        var rows=List.of(new WindowsOcr.Row("상호: 가게",10,20));
        var first=new WindowsOcr.Result("상호: 가게\n2026-12-10","PaddleOCR",List.of(),rows);
        int[] calls={0};
        var reader=new PaddleOcr(JsonMapper.builder().build(),1){
            @Override protected WindowsOcr.Result recognize(Path path,OcrSettings.Selection s){
                if(calls[0]++==0)return first;throw new ReadTimeout(1);
            }
        };
        var result=reader.read(image(),selected());
        assertEquals(first.text(),result.text());assertEquals(rows,result.rows());
        assertTrue(result.message().contains("먼저 읽은 결과를 유지"));assertEquals(2,calls[0]);
    }
    @Test void timeoutWithoutAnyRecognizedTextStillFails() throws Exception {
        int[] calls={0};
        var reader=new PaddleOcr(JsonMapper.builder().build(),1){
            @Override protected WindowsOcr.Result recognize(Path path,OcrSettings.Selection s){
                if(calls[0]++==0)return new WindowsOcr.Result("","PaddleOCR");throw new ReadTimeout(1);
            }
        };
        Path path=image();assertThrows(PaddleOcr.ReadTimeout.class,()->reader.read(path,selected()));
        assertEquals(2,calls[0]);
    }
    @Test void timeoutOnFirstReadDoesNotProduceSuccessfulEmptyResult() throws Exception {
        var reader=new PaddleOcr(JsonMapper.builder().build(),1){
            @Override protected WindowsOcr.Result recognize(Path path,OcrSettings.Selection s){throw new ReadTimeout(1);}
        };
        Path path=image();assertThrows(PaddleOcr.ReadTimeout.class,()->reader.read(path,selected()));
    }
}
