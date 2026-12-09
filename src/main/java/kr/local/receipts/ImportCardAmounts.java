package kr.local.receipts;

import java.util.*;

/** 카드 엑셀의 원본 금액은 유지하고 차액 보완값만 별도로 제공합니다. */
public final class ImportCardAmounts {
    private ImportCardAmounts() {}
    public record Input(String exempt,String service,boolean restrictedText) {}
    public record Result(String code,String label,Long supply,Long vat,String reason) {
        public boolean completed(){return "COMPLETED".equals(code);}
    }
    public static Result evaluate(ImportAnalysis.Transaction row){
        Long supply=row.supply(),vat=row.vat();var input=row.cardAmountInput();
        if(input==null||supply!=null&&vat!=null)return new Result("ORIGINAL","원본값 사용",supply,vat,"");
        if(row.amount()==null||supply==null&&vat==null)return new Result("MISSING","보완 불가",supply,vat,"총액과 공급가액·부가세 중 한 항목이 필요합니다. 빈칸은 0원으로 계산하지 않습니다.");
        if(input.restrictedText()||charge(input.exempt())||charge(input.service()))
            return new Result("BLOCKED","차액 보완 보류",supply,vat,"면세·비과세·봉사료 정보가 있어 총액을 공급가액과 부가세만으로 나눌 수 없습니다.");
        try{
            long known=supply==null?vat:supply,difference=Math.subtractExact(row.amount(),known);
            if(row.amount()>=0&&(known<0||difference<0)||row.amount()<0&&(known>0||difference>0))
                return new Result("INVALID","차액 보완 보류",supply,vat,"총액과 기재 금액의 부호 또는 크기가 맞지 않습니다.");
            String field=supply==null?"공급가액":"부가세",knownField=supply==null?"부가세":"공급가액";
            return new Result("COMPLETED","차액 보완",supply==null?difference:supply,vat==null?difference:vat,
                field+" 차액 보완: 총액 "+row.amount()+" - 원본 "+knownField+" "+known+" = "+difference+". 원본에 기재된 값과 구분하며 독립적인 금액 일치 검증은 아닙니다.");
        }catch(ArithmeticException error){return new Result("OUT_OF_RANGE","차액 보완 보류",supply,vat,"차액 계산 범위를 초과했습니다. 원본을 확인하세요.");}
    }
    private static boolean charge(String value){
        String text=Objects.toString(value,"").replaceAll("[\\s,₩원]","");
        if(text.isEmpty())return false;
        try{return new java.math.BigDecimal(text).signum()!=0;}catch(NumberFormatException error){return true;}
    }
    static Input input(Map<String,String> cells){
        String text=cells.getOrDefault("description","")+" "+cells.getOrDefault("type","");
        return new Input(cells.getOrDefault("exempt",""),cells.getOrDefault("service",""),text.matches("(?s).*(면세|비과세|봉사료|서비스료).*"));
    }
}
