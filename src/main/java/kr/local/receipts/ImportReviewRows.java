package kr.local.receipts;

import java.util.*;

/** Export-only projection: review decisions and accounting totals are not changed. */
final class ImportReviewRows {
    static final String[] HEADINGS={"검토 구분","거래일","자료 종류","거래처","거래금액","통화","검토 결과","집계 반영","검토 필요",
            "원본 부가세","조정 전 공제 후보","조정 후 공제 후보","중복 제외 세액","공제 보류 후보","취소 조정 세액","검토 사유",
            "원본 파일","원본 위치","비교 대상","사업자번호","시각","입금액","출금액","원거래일","원사용액","신고기간 확인","판단일시"};
    private ImportReviewRows() {}
    static List<Object[]> combine(List<Object[]> duplicates,List<Object[]> vatDuplicates,List<Object[]> cancellations) {
        var rows=new ArrayList<Object[]>();
        // Source arrays follow the existing review collectors in ImportWorkbook.
        for(var source:duplicates){
            var row=new Object[HEADINGS.length];
            row[0]="거래 중복";row[1]=source[1];row[2]=source[0];row[3]=source[3];row[4]=source[4];row[5]=source[7];
            row[6]=source[10];row[7]=source[11];row[8]="보류".equals(source[11])?"필요":"";
            row[15]=source[13];row[16]=source[8];row[17]=source[9];row[18]=source[12];row[20]=source[2];
            row[21]=source[5];row[22]=source[6];row[26]=source[14];rows.add(row);
        }
        for(var source:vatDuplicates){
            var row=new Object[HEADINGS.length];
            row[0]="중복 공제";row[1]=source[1];row[2]=source[0];row[3]=source[2];row[4]=source[4];row[5]=source[17];
            row[6]=source[10];row[7]="원본 거래 유지";row[8]=source[11];
            row[9]=source[5];row[10]=source[6];row[11]=source[7];row[12]=source[8];row[13]=source[9];
            row[15]=source[12];row[16]=source[13];row[17]=source[14];row[18]=source[15];row[19]=source[3];row[26]=source[16];rows.add(row);
        }
        for(var source:cancellations){
            var row=new Object[HEADINGS.length];
            row[0]="취소·환불";row[1]=source[0];row[2]="법인카드";row[3]=source[1];row[4]=source[2];row[5]=source[16];
            row[6]=source[4];row[7]="원본 부호로 반영";row[8]=source[17];
            row[9]=source[3];row[10]=source[8];row[11]=source[15];row[13]=source[10];row[14]=source[9];
            row[15]=source[12];row[16]=source[13];row[17]=source[14];row[18]=source[7];
            row[23]=source[5];row[24]=source[6];row[25]=source[11];rows.add(row);
        }
        return List.copyOf(rows);
    }
}
