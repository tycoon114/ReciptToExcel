package kr.local.receipts;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.any;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.nio.file.*;
import java.util.concurrent.atomic.AtomicReference;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.web.server.ResponseStatusException;

class ReceiptRegionOcrTest {
    @TempDir Path temp;
    Path original;
    LedgerRepository repo;
    ReceiptService receipts;
    SelectedReceiptOcr ocr;
    ReceiptRegionOcr region;
    Expense expense;
    final AtomicReference<Path> cropped=new AtomicReference<>();

    @BeforeEach void setup()throws Exception{
        original=temp.resolve("original.png");
        var photo=new BufferedImage(100,80,BufferedImage.TYPE_INT_RGB);photo.setRGB(10,20,Color.RED.getRGB());
        ImageIO.write(photo,"png",original.toFile());photo.flush();
        repo=mock(LedgerRepository.class);receipts=mock(ReceiptService.class);ocr=mock(SelectedReceiptOcr.class);
        expense=mock(Expense.class);when(expense.version()).thenReturn(3);when(expense.imagePath()).thenReturn("original.png");
        when(repo.get(5)).thenReturn(expense);when(receipts.image(5)).thenReturn(original);
        region=new ReceiptRegionOcr(repo,receipts,ocr);
        when(ocr.readRegion(any(Path.class))).thenAnswer(call->{
            Path path=call.getArgument(0);cropped.set(path);
            var image=ImageIO.read(path.toFile());
            try{assertEquals(40,image.getWidth());assertEquals(20,image.getHeight());assertEquals(Color.RED.getRGB(),image.getRGB(0,0));}
            finally{image.flush();}
            return new WindowsOcr.Result("공책\n사무용품","영역 OCR");
        });
    }
    ReceiptRegionOcr.Selection area(){return new ReceiptRegionOcr.Selection(3,100,80,10,20,40,20);}

    @Test void readsOnlySelectedPixelsAndDoesNotWriteReceiptOrOriginal()throws Exception{
        byte[] before=Files.readAllBytes(original);
        var result=region.read(5,area());
        assertEquals("공책\n사무용품",result.text());assertEquals(3,result.version());
        assertArrayEquals(before,Files.readAllBytes(original));assertFalse(Files.exists(cropped.get()));
        verify(repo,times(2)).get(5);verifyNoMoreInteractions(repo);
        verify(receipts).image(5);verifyNoMoreInteractions(receipts);verify(ocr).readRegion(any(Path.class));
    }
    @Test void rejectsBoundsSmallRegionsStaleViewsAndWrongImageDimensions(){
        assertEquals(400,assertThrows(ResponseStatusException.class,()->region.read(5,new ReceiptRegionOcr.Selection(3,100,80,90,20,40,20))).getStatusCode().value());
        assertEquals(400,assertThrows(ResponseStatusException.class,()->region.read(5,new ReceiptRegionOcr.Selection(3,100,80,10,20,2,20))).getStatusCode().value());
        assertEquals(400,assertThrows(ResponseStatusException.class,()->region.read(5,new ReceiptRegionOcr.Selection(3,100,80,Integer.MAX_VALUE,20,40,20))).getStatusCode().value());
        assertEquals(409,assertThrows(ResponseStatusException.class,()->region.read(5,new ReceiptRegionOcr.Selection(4,100,80,10,20,40,20))).getStatusCode().value());
        assertEquals(409,assertThrows(ResponseStatusException.class,()->region.read(5,new ReceiptRegionOcr.Selection(3,101,80,10,20,40,20))).getStatusCode().value());
        verifyNoInteractions(ocr);
    }
    @Test void rejectsResultIfReceiptChangesDuringRecognition(){
        var changed=mock(Expense.class);when(changed.version()).thenReturn(4);when(changed.imagePath()).thenReturn("original.png");
        when(repo.get(5)).thenReturn(expense,changed);
        assertEquals(409,assertThrows(ResponseStatusException.class,()->region.read(5,area())).getStatusCode().value());
        assertNotNull(cropped.get());assertFalse(Files.exists(cropped.get()));
    }
    @Test void removesTemporaryCropOnOcrFailure()throws Exception{
        byte[] before=Files.readAllBytes(original);
        doAnswer(call->{cropped.set(call.getArgument(0));throw ReceiptService.bad("OCR failed");}).when(ocr).readRegion(any(Path.class));
        assertThrows(ResponseStatusException.class,()->region.read(5,area()));
        assertFalse(Files.exists(cropped.get()));assertArrayEquals(before,Files.readAllBytes(original));
    }
    @Test void refusesManualEntriesWithoutAnImage(){
        when(expense.imagePath()).thenReturn(null);
        assertThrows(ResponseStatusException.class,()->region.read(5,area()));verifyNoInteractions(ocr);
    }
}
