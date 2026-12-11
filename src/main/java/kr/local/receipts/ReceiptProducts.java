package kr.local.receipts;

import java.util.Objects;

/** null 수정값은 OCR 사용, 빈 수정값은 사용자가 의도적으로 품명을 비운 상태입니다. */
public record ReceiptProducts(String extracted,String manual) {
    public ReceiptProducts {
        extracted=Objects.toString(extracted,"");
    }
    public String effective(){return manual==null?extracted:manual;}
    public boolean edited(){return manual!=null;}
    public static ReceiptProducts empty(){return new ReceiptProducts("",null);}
    public static String clean(String value){
        if(value==null)return null;
        String text=value.replace("\r\n","\n").replace('\r','\n').strip();
        if(text.length()>4000)throw ReceiptService.bad("구입 품명은 4,000자 이내로 입력해 주세요.");
        return text.lines().map(String::strip).filter(s->!s.isBlank()).collect(java.util.stream.Collectors.joining("\n"));
    }
}
