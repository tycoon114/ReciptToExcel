package kr.local.receipts;

import jakarta.validation.constraints.*;
import java.awt.Rectangle;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.*;
import java.util.Objects;
import javax.imageio.ImageIO;
import org.springframework.stereotype.Service;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

/** 선택 영역의 임시 사본만 OCR로 읽으며 영수증·금액·버전은 저장하지 않습니다. */
@Service
public class ReceiptRegionOcr {
    public record Selection(@NotNull @Min(0) Integer version,
            @Min(1) @Max(10000) int imageWidth,@Min(1) @Max(10000) int imageHeight,
            @Min(0) int x,@Min(0) int y,@Min(3) int width,@Min(3) int height) {}
    public record Result(String text,String message,int version) {}
    private final LedgerRepository repo;
    private final ReceiptService receipts;
    private final SelectedReceiptOcr ocr;
    public ReceiptRegionOcr(LedgerRepository repo,ReceiptService receipts,SelectedReceiptOcr ocr){
        this.repo=repo;this.receipts=receipts;this.ocr=ocr;
    }

    public Result read(long id,Selection area){
        Expense before=repo.get(id);checkVersion(before,area.version());
        if(before.taxInvoice()!=null)throw ReceiptService.bad("영역 인식은 일반 영수증에서 사용해 주세요.");
        if(before.imagePath()==null)throw ReceiptService.bad("영역 인식에 사용할 영수증 사진이 없습니다.");
        Path temporary=null;BufferedImage crop=null;
        try {
            try(var input=ImageIO.createImageInputStream(receipts.image(id).toFile())){
                if(input==null)throw new IOException("Missing image stream");
                var readers=ImageIO.getImageReaders(input);
                if(!readers.hasNext())throw new IOException("Unsupported image");
                var reader=readers.next();
                try {
                    reader.setInput(input);
                    int width=reader.getWidth(0),height=reader.getHeight(0);
                    if(width>10000||height>10000||(long)width*height>30_000_000)
                        throw ReceiptService.bad("영수증 이미지 크기가 영역 인식 제한을 초과했습니다.");
                    if(area.imageWidth()!=width||area.imageHeight()!=height)
                        throw conflict("사진 크기가 바뀌었습니다. 검토 창을 다시 열어 영역을 선택해 주세요.");
                    if(area.x()<0||area.y()<0||area.width()<3||area.height()<3
                            ||(long)area.x()+area.width()>width||(long)area.y()+area.height()>height)
                        throw ReceiptService.bad("사진 안에서 가로·세로 3픽셀 이상의 영역을 선택해 주세요.");
                    var params=reader.getDefaultReadParam();
                    params.setSourceRegion(new Rectangle(area.x(),area.y(),area.width(),area.height()));
                    crop=reader.read(0,params);
                }finally{reader.dispose();}
            }
            if(crop.getColorModel().hasAlpha()){
                var opaque=new BufferedImage(crop.getWidth(),crop.getHeight(),BufferedImage.TYPE_INT_RGB);
                var graphics=opaque.createGraphics();
                try{graphics.setColor(Color.WHITE);graphics.fillRect(0,0,opaque.getWidth(),opaque.getHeight());graphics.drawImage(crop,0,0,null);}
                finally{graphics.dispose();crop.flush();}
                crop=opaque;
            }
            temporary=Files.createTempFile("receipt-region-",".png");
            if(!ImageIO.write(crop,"png",temporary.toFile()))throw new IOException("Cannot write crop");
            var read=ocr.readRegion(temporary);
            Expense after=repo.get(id);checkVersion(after,area.version());
            if(!Objects.equals(before.imagePath(),after.imagePath()))throw conflict("읽는 동안 사진이 바뀌었습니다. 다시 열어 주세요.");
            String text=Objects.toString(read.text(),"");
            String message=Objects.toString(read.message(),"")+" · 선택 영역만 읽었습니다. 원본·금액·저장 내용은 변경하지 않았습니다.";
            if(text.length()>20000){text=text.substring(0,20000);message+=" 결과가 길어 앞의 20,000자만 표시합니다.";}
            return new Result(text,message,after.version());
        }catch(IOException e){throw ReceiptService.bad("영수증 영역 이미지를 읽지 못했습니다. 사진을 다시 열어 주세요.");}
        finally{
            if(crop!=null)crop.flush();
            if(temporary!=null)try{Files.deleteIfExists(temporary);}catch(IOException e){
                org.slf4j.LoggerFactory.getLogger(ReceiptRegionOcr.class).warn("영역 인식 임시 파일을 정리하지 못했습니다.");
            }
        }
    }
    private void checkVersion(Expense value,Integer version){
        if(version==null||value.version()!=version)throw conflict("영수증이 다른 창에서 변경되었습니다. 검토 창을 다시 열어 주세요.");
    }
    private ResponseStatusException conflict(String message){return new ResponseStatusException(HttpStatus.CONFLICT,message);}
}
