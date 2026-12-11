package kr.local.receipts;

import java.util.*;
import java.util.regex.*;

/** 영수증 품목 표의 이름만 추출합니다. 총액·세액·수량 계산에는 사용하지 않습니다. */
final class ReceiptProductParser {
    private ReceiptProductParser() {}
    private static final Pattern MONEY=Pattern.compile("(?<![\\p{L}\\p{N}])[-+]?\\d{1,3}(?:[,，.]\\d{3})+(?:원)?");
    private static final Pattern TRAILING=Pattern.compile("\\s+[-+]?\\d[\\d,.]*(?:원|개|EA|ea)?(?:\\s+[-+]?\\d[\\d,.]*(?:원|개|EA|ea)?){0,3}\\s*$");
    private static final Pattern LETTER=Pattern.compile("[\\p{L}]");
    private static final Pattern STRONG_ROW=Pattern.compile("^.*[\\p{L}].*\\s+\\d{1,3}\\s+[-+]?\\d[\\d,.]*(?:원)?\\s*$");
    private static final Pattern END=Pattern.compile("^(?:총품목|총수량|총금액|합계|총액|결제금액|결제대상|카드매출|과세물품|과세금액|면세금액|공급가액|공급가|부가세|받을금액|받은금액|거스름돈|신용카드|현금영수증|카드결제|결제수단|승인번호|승인일시|카드번호|매입사|일시불|할부개월|봉사료).*");

    static String extract(String text) {
        if(text==null||text.isBlank())return "";
        boolean explicitHeader=text.lines().map(s->s.replaceAll("[\\s\\[\\]():：=*·]","")).anyMatch(ReceiptProductParser::header);
        List<String> names=new ArrayList<>();boolean table=false,inferred=false;String pending="";int length=0;
        for(String original:text.split("\\R")) {
            String line=original.strip().replaceAll("[\\t\\u00a0]+"," ");
            if(line.isBlank()||line.matches("[-=_─━.*•· ]{3,}"))continue;
            String compact=line.replaceAll("[\\s\\[\\]():：=*·]","");
            if(header(compact)){table=true;inferred=false;pending="";continue;}
            if(!table){
                if(explicitHeader||!strongRow(line))continue;
                table=true;inferred=true;
            }
            if(END.matcher(compact).matches()||compact.matches("(?:카드|현금)[-+₩￦0-9,.원]*"))break;
            if(inferred&&!strongRow(line)){pending="";continue;}
            if(compact.matches("(?:단가|수량|금액|가격|규격|품목일자)+")||line.matches("[0-9]{12,}"))continue;
            if(line.matches("^(?:할인|쿠폰|할인금액|할인합계)(?:\\s|[:：]).*")){pending="";continue;}
            Matcher money=MONEY.matcher(line),trailing=TRAILING.matcher(line);
            int at=-1;
            if(line.matches("[-+₩￦0-9.,원\\s]+"))at=0;
            else {
                if(money.find())at=money.start();
                if(trailing.find())at=at<0?trailing.start():Math.min(at,trailing.start());
            }
            // 가격이 다음 줄에 인쇄되거나 OCR 행이 갈라진 경우 한 줄의 품명을 보류합니다.
            if(at<0) {
                if(LETTER.matcher(line).find()&&line.length()<=200)pending=pending.isBlank()?line:(pending+" "+line);
                if(pending.length()>200)pending="";
                continue;
            }
            String name=line.substring(0,at).strip();
            if(!pending.isBlank()){name=pending+(name.isBlank()?"":" "+name);pending="";}
            name=name.replaceFirst("^\\s*(?:\\d{1,3}[.)]\\s*|[*•·]+\\s*)","")
                    .replaceFirst("\\s+[xX×]$","").strip();
            if(name.isBlank()||name.length()>200||!LETTER.matcher(name).find()||name.matches("(?:할인|쿠폰|할인금액|할인합계)"))continue;
            if(length+name.length()+1>4000||names.size()>=100)break;
            names.add(name);length+=name.length()+1;
        }
        return String.join("\n",names);
    }

    private static boolean header(String compact) {
        if(compact.matches("(?:상품명|상품|품명|품목명|품목|메뉴명|메뉴)(?:단가|수량|금액|가격|규격|내역|명|원|₩)*"))return true;
        return compact.matches(".*(?:상품명|품명|품목명|메뉴명).*")
                && compact.matches(".*(?:단가|수량|금액).*");
    }
    /** 표 제목이 없는 경우에도 품명 + 수량 + 금액 형태가 명확한 행만 후보로 받습니다. */
    private static boolean strongRow(String line){
        return STRONG_ROW.matcher(line).matches()
                && !line.matches("(?i)^(?:TEL|전화|연락처|사업자|승인|카드번호|판매시간|영수번호|영수증번호|주문번호|테이블|고객센터).*");
    }
}
