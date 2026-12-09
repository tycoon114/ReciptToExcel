package kr.local.receipts;

import java.util.*;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;

/** 기존 상세 소계에 연결하는 출력 전용 요약. 공제·불공제·보류 판단은 변경하지 않습니다. */
final class ImportVatSummaryLayout {
    static final int DETAIL_START=15;
    private ImportVatSummaryLayout() {}
    static void apply(XSSFWorkbook book){
        var sheet=book.getSheet("부가세 요약");
        var detail=new HashMap<String,Integer>();
        for(var row:sheet)if(row.getCell(0)!=null)detail.put(row.getCell(0).toString(),row.getRowNum()+DETAIL_START+1);
        int last=sheet.getLastRowNum();sheet.shiftRows(0,last,DETAIL_START,true,false);
        for(int i=0;i<DETAIL_START;i++){
            var row=sheet.createRow(i);for(int col=0;col<3;col++)row.createCell(col).setCellValue("");
            row.setHeightInPoints(30);
        }
        var normal=style(book,11,false,IndexedColors.WHITE,IndexedColors.BLACK,false);
        var title=style(book,18,true,IndexedColors.WHITE,IndexedColors.DARK_BLUE,false);
        var notice=style(book,11,true,IndexedColors.LEMON_CHIFFON,IndexedColors.DARK_RED,false);
        var subtotal=style(book,24,true,IndexedColors.PALE_BLUE,IndexedColors.DARK_BLUE,true);
        var total=style(book,32,true,IndexedColors.DARK_BLUE,IndexedColors.WHITE,true);
        var other=style(book,18,true,IndexedColors.LIGHT_YELLOW,IndexedColors.BROWN,true);
        for(int i=0;i<DETAIL_START;i++)for(var cell:sheet.getRow(i))cell.setCellStyle(normal);
        text(sheet,0,0,"부가세 공제 후보 요약",title);merge(sheet,0);
        text(sheet,1,0,"조회 범위",normal);formula(sheet,1,"B"+required(detail,"조회 범위"),normal);
        text(sheet,1,2,"원화 기준 · 현재 검토 결과의 후보 금액",normal);
        text(sheet,2,0,"세무사 확인 전 참고 금액이며, 확정 환급액이 아닙니다. 미조회·미검토 내역에 따라 달라질 수 있습니다.",notice);merge(sheet,2);sheet.getRow(2).setHeightInPoints(34);
        String count="B"+required(detail,"카드 거래"),card="B"+required(detail,"공제 후보 세액 (원)"),invoice="B"+required(detail,"매입 세금계산서 공제 후보 소계 (원)");
        text(sheet,3,0,"카드 공제 후보 소계",normal);
        formula(sheet,3,knownOrUnreviewed(card,count),subtotal);
        text(sheet,3,2,"기존 카드 소계 연결 · 취소·중복 공제 조정 반영",normal);
        text(sheet,4,0,"매입 세금계산서 공제 후보 소계",normal);formula(sheet,4,invoice,subtotal);
        text(sheet,4,2,"기존 매입 소계 연결 · 매출 제외 · 중복 공제 조정 반영",normal);
        text(sheet,5,0,"공제 후보 합계",normal);formula(sheet,5,"IF(COUNT(B4:B5)=2,SUM(B4:B5),\"미검토\")",total);
        text(sheet,5,2,"카드 + 매입 세금계산서 · 조정 금액을 다시 차감하지 않습니다.",normal);
        sheet.getRow(3).setHeightInPoints(46);sheet.getRow(4).setHeightInPoints(46);sheet.getRow(5).setHeightInPoints(58);sheet.getRow(6).setHeightInPoints(12);
        text(sheet,7,0,"카드 불공제 검토 세액",normal);formula(sheet,7,knownOrUnreviewed("B"+required(detail,"불공제 분류 세액 (원)"),count),other);
        text(sheet,7,2,"접대비·개인용 등 현재 불공제로 분류된 카드 세액",normal);
        text(sheet,8,0,"매입 세금계산서 불공제 검토 세액",normal);formula(sheet,8,"B"+required(detail,"매입 세금계산서 불공제 검토 세액 (원)"),other);
        text(sheet,8,2,"현재 불공제로 분류된 매입 세금계산서 세액",normal);
        text(sheet,9,0,"취소 검토 보류 후보 세액",normal);formula(sheet,9,"B"+required(detail,"취소 검토 보류 후보 (원)"),other);
        text(sheet,9,2,"기존 취소 검토에서 보류한 후보 · 불공제와 별도",normal);
        text(sheet,10,0,"중복 공제 보류 후보 세액",normal);formula(sheet,10,"B"+required(detail,"중복 공제 보류 후보 (원)"),other);
        text(sheet,10,2,"기존 카드·매입 세금계산서 대조에서 보류한 후보",normal);
        text(sheet,11,0,"중복 공제 제외 세액",normal);formula(sheet,11,"B"+required(detail,"중복 제외 세액 (원)"),other);
        text(sheet,11,2,"다른 증빙에서 한 번 반영하여 제외 · 불공제가 아닙니다.",normal);
        for(int i=7;i<=11;i++)sheet.getRow(i).setHeightInPoints(38);
        text(sheet,12,0,"보류 항목은 서로 겹칠 수 있어 합산하지 않습니다. 세액 미기재·미조회 등 금액을 산출하지 못한 내역은 보류 금액에 모두 포함되지 않습니다.",normal);merge(sheet,12);sheet.getRow(12).setHeightInPoints(34);
        text(sheet,13,0,"공제 후보는 현재 확인된 범위의 금액입니다. 누락·미확인 건수와 거래별 사유는 아래 상세 내역 및 검토내역 시트에서 확인하세요.",normal);merge(sheet,13);sheet.getRow(13).setHeightInPoints(30);
        text(sheet,14,0,"상세 집계 · 기존 소계 및 검토 근거",title);merge(sheet,14);sheet.getRow(14).setHeightInPoints(30);
        sheet.setColumnWidth(0,43*256);sheet.setColumnWidth(1,38*256);sheet.setColumnWidth(2,78*256);
        sheet.setAutoFilter(new CellRangeAddress(DETAIL_START,last+DETAIL_START,0,2));sheet.createFreezePane(0,3);
        var evaluator=book.getCreationHelper().createFormulaEvaluator();
        for(int row:List.of(1,3,4,5,7,8,9,10,11))evaluator.evaluateFormulaCell(sheet.getRow(row).getCell(1));
        book.setForceFormulaRecalculation(true);
    }
    private static int required(Map<String,Integer> detail,String label){
        var row=detail.get(label);if(row==null)throw new IllegalArgumentException("부가세 요약 항목이 없습니다: "+label);return row;
    }
    private static String knownOrUnreviewed(String value,String count){return "IF(ISNUMBER("+value+"),"+value+",IF("+count+"=0,0,\"미검토\"))";}
    private static void text(org.apache.poi.ss.usermodel.Sheet sheet,int row,int col,String value,CellStyle style){var cell=sheet.getRow(row).getCell(col);cell.setCellValue(value);cell.setCellStyle(style);}
    private static void formula(org.apache.poi.ss.usermodel.Sheet sheet,int row,String formula,CellStyle style){var cell=sheet.getRow(row).getCell(1);cell.setCellFormula(formula);cell.setCellStyle(style);}
    private static void merge(org.apache.poi.ss.usermodel.Sheet sheet,int row){sheet.addMergedRegion(new CellRangeAddress(row,row,0,2));}
    private static CellStyle style(XSSFWorkbook book,int size,boolean bold,IndexedColors background,IndexedColors color,boolean money){
        var style=book.createCellStyle();var font=book.createFont();font.setFontHeightInPoints((short)size);font.setBold(bold);font.setColor(color.getIndex());style.setFont(font);
        style.setFillForegroundColor(background.getIndex());style.setFillPattern(FillPatternType.SOLID_FOREGROUND);style.setVerticalAlignment(VerticalAlignment.CENTER);style.setWrapText(true);
        if(money){style.setAlignment(HorizontalAlignment.RIGHT);style.setDataFormat(book.createDataFormat().getFormat("#,##0\"원\";[Red]-#,##0\"원\""));}
        return style;
    }
}
