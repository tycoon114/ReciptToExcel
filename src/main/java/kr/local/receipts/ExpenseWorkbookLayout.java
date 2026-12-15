package kr.local.receipts;

import java.util.*;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.ss.util.CellRangeAddress;

/** 공유 열·수식·구글 전송 데이터는 유지하며 기존 지출장부의 표시만 정리합니다. */
final class ExpenseWorkbookLayout {
    private ExpenseWorkbookLayout() {}

    static void apply(Workbook book,Sheet ledger,Sheet summary,boolean template) {
        removeTemplateCredits(summary);
        book.setSheetOrder(ledger.getSheetName(),0);
        book.setActiveSheet(0);book.setSelectedTab(0);book.setFirstVisibleTab(0);
        for(int i=0;i<book.getNumberOfFonts();i++) {
            Font f=book.getFontAt(i);f.setFontName("맑은 고딕");
            f.setFontHeightInPoints((short)(f.getFontHeightInPoints()>14?14:10));
        }
        Font bold=book.createFont();bold.setFontName("맑은 고딕");bold.setFontHeightInPoints((short)10);bold.setBold(true);
        Map<String,CellStyle> styles=new HashMap<>();
        for(Sheet sheet:book) {
            boolean guide=sheet.getSheetName().equals("부가세검토안내");
            int columns=guide?2:sheet.getRow(3).getLastCellNum();
            for(Row row:sheet) {
                if (row.getZeroHeight()) continue;
                if(!guide&&row.getRowNum()<3) {
                    if(row.getRowNum()==1&&row.getCell(0)!=null){
                        CellStyle note=book.createCellStyle();note.cloneStyleFrom(row.getCell(0).getCellStyle());note.setWrapText(true);
                        row.getCell(0).setCellStyle(note);row.setHeightInPoints(38);
                    }
                    continue;
                }
                boolean total=false;
                for(Cell c:row)if(c.getCellType()==CellType.STRING&&"합계".equals(c.getStringCellValue())){total=true;break;}
                final boolean isTotal=total;
                if(!guide)row.setHeightInPoints(row.getRowNum()==3?32:sheet==ledger&&template?30:36);
                if(sheet==ledger&&row.getRowNum()>3&&!template){
                    Cell names=row.getCell(ExcelExporter.PRODUCT_NAMES_COLUMN);
                    if(names!=null&&names.getCellType()==CellType.STRING){
                        int lines=(int)names.getStringCellValue().lines().count();
                        row.setHeightInPoints(Math.min(120,Math.max(36,lines*15+8)));
                    }
                }
                for(int c=0;c<columns;c++) {
                    Cell cell=row.getCell(c,Row.MissingCellPolicy.CREATE_NULL_AS_BLANK);
                    String key=cell.getCellStyle().getIndex()+":"+isTotal;
                    CellStyle styled=styles.computeIfAbsent(key,ignored->{
                        CellStyle s=book.createCellStyle();s.cloneStyleFrom(cell.getCellStyle());
                        s.setBorderTop(BorderStyle.THIN);s.setBorderBottom(BorderStyle.THIN);s.setBorderLeft(BorderStyle.THIN);s.setBorderRight(BorderStyle.THIN);
                        s.setTopBorderColor(IndexedColors.GREY_25_PERCENT.getIndex());s.setBottomBorderColor(IndexedColors.GREY_25_PERCENT.getIndex());
                        s.setLeftBorderColor(IndexedColors.GREY_25_PERCENT.getIndex());s.setRightBorderColor(IndexedColors.GREY_25_PERCENT.getIndex());
                        s.setVerticalAlignment(VerticalAlignment.CENTER);s.setWrapText(true);
                        if(isTotal){s.setFont(bold);s.setFillForegroundColor(IndexedColors.PALE_BLUE.getIndex());s.setFillPattern(FillPatternType.SOLID_FOREGROUND);}
                        return s;
                    });cell.setCellStyle(styled);
                }
            }
            sheet.setDisplayGridlines(false);
        }
        if(!template) {
            // 주요 입력 열과 마지막 비고는 보이고 처리 메타데이터만 접습니다.
            collapse(ledger,ExcelExporter.column("관리ID"),ExcelExporter.column("관리ID"));
            collapse(ledger,ExcelExporter.column("부가세 공제 검토"),ExcelExporter.column("공제 검토 사유"));
            collapse(ledger,ExcelExporter.column("검토상태"),ExcelExporter.column("비고")-1);
        }
        for(Sheet sheet:List.of(ledger,summary)) {
            sheet.getPrintSetup().setPaperSize(PrintSetup.A4_PAPERSIZE);sheet.getPrintSetup().setLandscape(true);
            sheet.getPrintSetup().setFitWidth((short)1);sheet.getPrintSetup().setFitHeight((short)0);sheet.setFitToPage(true);
            sheet.setRepeatingRows(new CellRangeAddress(3,3,-1,-1));sheet.getFooter().setRight("&P / &N");
            int first=sheet==ledger&&!template?ExcelExporter.column("지출일자"):0;
            int last=sheet==summary?2:ExcelExporter.LAST_COLUMN;
            book.setPrintArea(book.getSheetIndex(sheet),first,last,0,sheet.getLastRowNum());
        }
        book.setSheetHidden(book.getSheetIndex("부가세검토안내"),true);
        if(book.getSheet("세금계산서품목")!=null)book.setSheetHidden(book.getSheetIndex("세금계산서품목"),true);
    }

    private static void collapse(Sheet sheet,int first,int last) {
        sheet.groupColumn(first,last);sheet.setColumnGroupCollapsed(first,true);
        for(int c=first;c<=last;c++)sheet.setColumnHidden(c,true);
    }

    /** 출력에서 불필요한 양식 제작 참고 문구를 제거합니다. */
    private static void removeTemplateCredits(Sheet sheet) {
        Set<Integer> rows=new HashSet<>();
        for(Row row:sheet){
            Cell cell=row.getCell(0);
            if(cell!=null&&cell.getCellType()==CellType.STRING) {
                String value=cell.getStringCellValue();
                if(value.startsWith("기준: Microsoft 경비 보고서")||value.startsWith("https://excel.cloud.microsoft/"))rows.add(row.getRowNum());
            }
        }
        for(int i=sheet.getNumMergedRegions()-1;i>=0;i--)if(rows.contains(sheet.getMergedRegion(i).getFirstRow()))sheet.removeMergedRegion(i);
        for(int r:rows)sheet.removeRow(sheet.getRow(r));
    }
}
