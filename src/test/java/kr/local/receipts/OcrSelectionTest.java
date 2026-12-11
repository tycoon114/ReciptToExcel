package kr.local.receipts;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;

class OcrSelectionTest {
    @TempDir Path temp;
    OcrSettings.Selection windows(){return new OcrSettings.Selection("WINDOWS","PP-OCRv5_server_det","","");}
    OcrSettings.Selection paddle() throws Exception {
        Path python=temp.resolve("python.exe");Files.writeString(python,"fake, never executed");
        Path cache=temp.resolve("cache");
        for(String model:List.of("PP-OCRv5_server_det","korean_PP-OCRv5_mobile_rec")){
            Path dir=cache.resolve("official_models").resolve(model);Files.createDirectories(dir);
            for(String file:List.of("inference.json","inference.pdiparams","inference.yml"))Files.writeString(dir.resolve(file),"test");
        }
        return new OcrSettings.Selection("PADDLE","PP-OCRv5_server_det",python.toString(),cache.toString());
    }
    @Test void selectionPersistsAndAppliesWithoutRestart() throws Exception {
        Path file=temp.resolve("settings.properties");var settings=new OcrSettings(file,windows());var selected=paddle();
        settings.save(selected);assertEquals(selected,settings.current());
        assertEquals(selected,new OcrSettings(file,windows()).current());
        settings.save(windows());assertEquals("WINDOWS",settings.current().engine());
    }
    @Test void missingModelNeverChangesSavedSelection() throws Exception {
        var settings=new OcrSettings(temp.resolve("settings.properties"),windows());settings.save(windows());
        var selected=paddle();Files.delete(Path.of(selected.cache()).resolve("official_models/korean_PP-OCRv5_mobile_rec/inference.json"));
        assertThrows(ResponseStatusException.class,()->settings.save(selected));
        assertEquals(windows(),settings.current());assertEquals(windows(),new OcrSettings(temp.resolve("settings.properties"),selected).current());
    }
    @Test void rejectsUnknownEngineAndDetector() {
        assertThrows(ResponseStatusException.class,()->OcrSettings.normalize(new OcrSettings.Selection("OTHER","PP-OCRv5_server_det","","")));
        assertThrows(ResponseStatusException.class,()->OcrSettings.normalize(new OcrSettings.Selection("WINDOWS","unexpected","","")));
    }
    @Test void routesToChosenEngineAndDoesNotFallbackOnFailure() throws Exception {
        var mapper=JsonMapper.builder().build();var settings=new OcrSettings(temp.resolve("settings.properties"),windows());
        int[] calls={0,0};
        var windows=new WindowsOcr(mapper){@Override public Result read(Path image){calls[0]++;return new Result("Windows","Windows");}};
        var paddle=new PaddleOcr(mapper,1){@Override public synchronized WindowsOcr.Result read(Path image,OcrSettings.Selection s){calls[1]++;throw ReceiptService.bad("Paddle test failure");}};
        var router=new SelectedReceiptOcr(windows,paddle,settings);
        assertEquals("Windows",router.read(temp).text());settings.save(paddle());
        assertThrows(ResponseStatusException.class,()->router.read(temp));assertArrayEquals(new int[]{1,1},calls);
        settings.save(windows());assertEquals("Windows",router.read(temp).text());assertArrayEquals(new int[]{2,1},calls);
    }

    @Test void regionReadsChosenEngineOnceWithoutReceiptFieldRecovery()throws Exception {
        var mapper=JsonMapper.builder().build();var settings=new OcrSettings(temp.resolve("region-settings.properties"),windows());
        int[] calls={0,0};
        var windows=new WindowsOcr(mapper){
            @Override public Result read(Path image){throw new AssertionError("Full-receipt OCR must not run for a region");}
            @Override protected Result readNative(Path image){calls[0]++;return new Result("Windows region","");}
        };
        var paddle=new PaddleOcr(mapper,1){
            @Override public WindowsOcr.Result read(Path image,OcrSettings.Selection value){throw new AssertionError("Full-receipt retry must not run for a region");}
            @Override public WindowsOcr.Result readRegion(Path image,OcrSettings.Selection value){calls[1]++;return new WindowsOcr.Result("Paddle region","");}
        };
        var router=new SelectedReceiptOcr(windows,paddle,settings);
        assertEquals("Windows region",router.readRegion(temp).text());settings.save(paddle());
        assertEquals("Paddle region",router.readRegion(temp).text());assertArrayEquals(new int[]{1,1},calls);
    }

}
