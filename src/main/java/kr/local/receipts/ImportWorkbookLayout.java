package kr.local.receipts;

import java.util.*;
import org.apache.poi.ss.usermodel.SheetVisibility;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.openxmlformats.schemas.spreadsheetml.x2006.main.CTCol;

/** 금액·판정 계산과 분리한 제출용 엑셀 표시 구성. 원본 열과 숨김 시트를 보존합니다. */
final class ImportWorkbookLayout {
    private ImportWorkbookLayout() {}
    private static final String[] SOURCE_HEADERS={"거래일 / 작성일","자료 종류","거래처","총액 / 이용금액","공급가액","부가세","계좌 입금액","계좌 출금액","계좌 잔액","거래 구분","승인 / 문서번호","원승인 / 원문서번호","거래처 사업자번호","시각","통화","적요 / 품목","추출 확인사항","원본 파일","원본 위치","자료 ID","과세유형","조회구분","조회일시","부가세 검토","공제 후보 세액","검토 사유","검토 규칙버전","금액 검증","금액 차이 (공급가액+부가세-합계)","금액 검증 사유","취소·수정 안내","사용 목적","업무 관련성","사용자 메모","사용 목적 입력 상태","사용자 확인일시","보완 저장일시","보완 후 검토","원본 적요","검토 적용 공급가액","검토 적용 부가세","금액 보완 상태","금액 보완 근거","원본 면세금액","원본 봉사료","조정 전 공제 후보","취소 조정 세액","검토 보류 후보","취소 연결 상태","연결 원본 위치","취소 검토 사유","영수증 사진","연결 영수증"};
    private static final int[] ORDER={0,1,9,2,12,3,6,7,39,40,41,15,31,32,33,34,51,52,4,5,43,44,42,8,10,11,13,14,16,17,18,19,20,21,22,23,24,25,26,27,28,29,30,35,36,37,38,45,46,47,48,49,50};
    static final int MAIN_COLUMNS=18;
    record Projection(String[] headings,List<Object[]> rows,Map<Object[],String> members) {}
    static Projection project(List<Object[]> sources,Map<Object[],String> sourceMembers){
        String[] headings=new String[ORDER.length];
        for(int i=0;i<ORDER.length;i++)headings[i]=switch(ORDER[i]){case 4->"원본 공급가액";case 5->"원본 부가세";default->SOURCE_HEADERS[ORDER[i]];};
        var rows=new ArrayList<Object[]>();var members=new IdentityHashMap<Object[],String>();
        for(var source:sources){
            // The final two source headers reserve cells populated later by embedReceipts.
            // Reject missing financial fields, but leave these two evidence cells empty here.
            if(source.length!=SOURCE_HEADERS.length-2)throw new IllegalArgumentException("통합내역 거래 열 구성이 맞지 않습니다.");
            var row=new Object[ORDER.length];
            for(int i=0;i<ORDER.length;i++)row[i]=ORDER[i]<source.length?source[ORDER[i]]:null;
            // Invoice totals are already recorded values. Account rows keep these fields blank.
            if(!"법인카드".equals(source[1])){
                row[8]=source[4];row[9]=source[5];
                if(source[4]!=null||source[5]!=null)row[10]="원본값 사용";
            }
            rows.add(row);String member=sourceMembers.get(source);if(member!=null)members.put(row,member);
        }
        return new Projection(headings,List.copyOf(rows),members);
    }
    static int column(org.apache.poi.ss.usermodel.Sheet sheet,String heading){
        for(var cell:sheet.getRow(0))if(heading.equals(cell.toString()))return cell.getColumnIndex();
        throw new IllegalArgumentException("엑셀 열을 찾지 못했습니다: "+heading);
    }
    static void apply(XSSFWorkbook book){
        List<String> visible=List.of("통합내역","부가세 요약","검토내역");
        for(int i=0;i<visible.size();i++)book.setSheetOrder(visible.get(i),i);
        for(int i=0;i<book.getNumberOfSheets();i++){
            book.setSheetVisibility(i,visible.contains(book.getSheetName(i))?SheetVisibility.VISIBLE:SheetVisibility.HIDDEN);
            book.getSheetAt(i).setSelected(i==0);
        }
        book.setActiveSheet(0);book.setSelectedTab(0);book.setFirstVisibleTab(0);
        var sheet=book.getSheet("통합내역");

        sheet.createFreezePane(4,1);
        for(int i=0;i<MAIN_COLUMNS;i++)if(i!=16&&i!=17)sheet.setColumnWidth(i,(i==3||i==11||i==14?28:i==4?20:18)*256);
        sheet.setColumnWidth(16,48*256);sheet.setColumnWidth(17,36*256);
        collapseDetails(sheet);
    }
    /** Emit one definition per column. Grouping individually sized columns through the
     * range helper can create overlapping CTCol ranges and hide only the first column. */
    private static void collapseDetails(org.apache.poi.xssf.usermodel.XSSFSheet sheet){
        var worksheet=sheet.getCTWorksheet();
        var columns=worksheet.getColsArray(0);
        var original=columns.getColList().stream().map(col->(CTCol)col.copy()).toList();
        columns.setColArray(new CTCol[0]);
        for(int i=0;i<ORDER.length;i++){
            long number=i+1;
            var col=columns.addNewCol();
            for(var source:original)if(source.getMin()<=number&&number<=source.getMax())col.set(source);
            col.setMin(number);col.setMax(number);col.setHidden(i>=MAIN_COLUMNS);
            col.setOutlineLevel((short)(i>=MAIN_COLUMNS?1:0));
            if(col.isSetCollapsed())col.unsetCollapsed();
        }
        // Excel places the +/- marker on the visible column after a collapsed group.
        var marker=columns.addNewCol();marker.setMin(ORDER.length+1);marker.setMax(ORDER.length+1);marker.setCollapsed(true);marker.setHidden(false);
        var format=worksheet.isSetSheetFormatPr()?worksheet.getSheetFormatPr():worksheet.addNewSheetFormatPr();
        format.setOutlineLevelCol((short)1);
        var properties=worksheet.isSetSheetPr()?worksheet.getSheetPr():worksheet.addNewSheetPr();
        var outline=properties.isSetOutlinePr()?properties.getOutlinePr():properties.addNewOutlinePr();
        outline.setSummaryRight(true);outline.setShowOutlineSymbols(true);
    }
}
