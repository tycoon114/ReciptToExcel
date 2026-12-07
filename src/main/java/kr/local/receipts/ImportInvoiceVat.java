package kr.local.receipts;

import java.time.*;
import java.util.*;

/** A provisional invoice-only review derived from immutable source values and saved annotations. */
final class ImportInvoiceVat {
    static final String VERSION="invoice-2026-12-04";
    public record Review(String code,String label,String reason,Long candidateVat,String rule,String ruleVersion) {}
    static Review evaluate(ImportAnalysis.Document document,ImportAnalysis.Transaction row) {
        var decision=evaluate(row,document.annotations().get(row.annotationKey()),LocalDate.now(ZoneId.of("Asia/Seoul")));
        if(!ImportTransactionDuplicates.included(document,row))
            return result("EXCLUDED","집계 제외",null,"DUPLICATE","중복 보류·제외 행입니다. 매입 세금계산서 소계에서 제외했습니다.");
        return decision;
    }
    static Review evaluate(ImportAnalysis.Transaction row,ImportAnnotations.Value value,LocalDate today) {
        if("매출".equals(row.type()))return result("NOT_PURCHASE","매출 · 매입공제 대상 아님",null,"SALES","매출 세금계산서는 매입세액 공제 후보에 포함하지 않습니다.");
        if(!"매입".equals(row.type()))return review("DIRECTION","매출·매입 구분을 확인해 주세요. 매입으로 확인된 문서만 공제 후보를 계산합니다.");
        if(row.amount()==null||row.amount()<=0||row.vat()!=null&&row.vat()<0||!text(row.originalReference()).isBlank())
            return review("CORRECTION","음수·수정 또는 금액 미확인 세금계산서입니다. 원문서와 수정 사유를 확인해야 합니다.");
        if(!"KRW".equals(row.currency()))return review("CURRENCY","원화 거래인지 확인해 주세요. 외화·통화 미확인 자료의 원화 세액을 추정하지 않습니다.");
        try{if(LocalDate.parse(text(row.date())).isAfter(today))return review("FUTURE_DATE","작성일이 오늘보다 뒤입니다. 작성일을 확인해 주세요.");}
        catch(java.time.DateTimeException error){return review("DATE","작성일을 확인해 주세요.");}
        if(!ReceiptMetadataParser.validBusinessNumber(row.businessNumber()))return review("SUPPLIER_NUMBER","공급자 사업자번호가 없거나 형식이 맞지 않습니다. 원본을 확인해 주세요.");
        if(text(row.reference()).isBlank())return review("DOCUMENT_NUMBER","세금계산서 문서·승인번호가 없습니다. 원본과 기재정보를 확인해 주세요.");
        if(!"MATCH".equals(row.amountValidation().code()))return review("AMOUNTS",row.amountValidation().reason());
        if(row.supply()<0||row.vat()<0)return review("AMOUNT_SIGN","공급가액·부가세의 부호와 수정 세금계산서 여부를 확인해 주세요.");
        if(row.vat()==0)return result("NO_VAT","세액 없음",0L,"ZERO_VAT","기재 부가세가 0원입니다. 빈칸을 0원으로 계산한 것이 아닙니다.");
        if(value==null)return review("ANNOTATIONS","사용 목적·업무 관련성 입력에서 해당 매입의 용도를 입력하고 저장·재검토해 주세요.");
        if("개인용".equals(value.businessRelation()))return result("NON_DEDUCTIBLE","불공제 검토",0L,"PERSONAL","개인용 지출로 입력되어 공제 후보에서 제외했습니다.");
        if("거래처 식사·접대".equals(value.purpose()))return result("NON_DEDUCTIBLE","불공제 검토",0L,"ENTERTAINMENT","거래처 식사·접대로 입력되어 업무용이라도 공제 후보에서 제외했습니다.");
        if(!"업무용".equals(value.businessRelation()))return review("BUSINESS_RELATION","업무 관련성이 "+value.businessRelation()+"입니다. 사업 귀속·혼합 사용의 안분 여부를 확인해 주세요.");
        if(value.purpose().isBlank()||"기타".equals(value.purpose()))return review("PURPOSE","구체적인 사용 목적을 선택해 주세요. 기타·미입력 지출을 자동 공제 후보로 넣지 않습니다.");
        if("차량 관련".equals(value.purpose()))return review("VEHICLE","차량 종류와 직접 영업용 여부를 확인해야 합니다. 업무용 선택만으로 공제하지 않습니다.");
        // Conflicting notes may require review, but can never turn an explicit exclusion into a deduction.
        String context=(ImportAnnotations.effectiveDescription(row,value)+" "+value.memo()).replaceAll("\\s","");
        if(context.contains("접대")||context.contains("개인용")||context.contains("면세사업")||context.contains("토지")||context.contains("비영업용승용"))
            return review("PURPOSE_CONFLICT","적요·메모에 공제 제외 또는 별도 검토가 필요한 내용이 있습니다. 선택한 사용 목적과 대조해 주세요.");
        if(!text(row.warning()).isBlank())return review("SOURCE_WARNING","원본 추출 확인사항이 남아 있습니다: "+row.warning());
        return result("CANDIDATE","공제 후보",row.vat(),"PURCHASE_BUSINESS",
                "매입 구분·기재 세액·금액 검증과 입력한 업무용 목적에 근거한 후보입니다. 공급받는 자, 적법한 발급·사업 귀속·면세사업 관련 여부 등은 원본과 세무사 확인이 필요합니다. 카드 증빙과의 중복 공제 조정은 별도 중복 공제 검토 결과를 적용합니다.");
    }
    private static String text(String value){return Objects.toString(value,"");}
    private static Review review(String rule,String reason){return result("REVIEW","검토 필요",null,rule,reason);}
    private static Review result(String code,String label,Long candidate,String rule,String reason){return new Review(code,label,reason,candidate,rule,VERSION);}
}
