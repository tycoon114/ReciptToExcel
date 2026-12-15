package kr.local.receipts;

import org.apache.poi.ss.usermodel.*;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.stereotype.Service;
import java.io.*;
import java.time.LocalDate;
import java.util.*;

/** 경비 분개와 취소 이력을 보존하며, 기본 보기에는 주요 기장 항목만 표시합니다. */
@Service
public class BookkeepingExporter {

    private final ReceiptPhotoRows photos;

    public BookkeepingExporter() {
        this(null);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public BookkeepingExporter(@org.springframework.beans.factory.annotation.Value("${app.data-dir}") String dataDirectory) {
        photos = new ReceiptPhotoRows(dataDirectory);
    }

    private static final List<String> JOURNAL_HEADERS=List.of("전표번호","기장일","거래일","거래시간","거래처","계정과목","적요","구입 품명","거래처주소","차변(원)","대변(원)","기장자",
            "부가세 공제 검토","공제 검토 사유","승인번호","사업자등록번호","거래처과세유형","사업자상태","사업자조회일시(UTC)");
    private static final List<String> CANCEL_HEADERS=List.of("전표번호","기장일","거래일","거래시간","거래처","적요","구입 품명","거래처주소","원전표 금액(원)","기장자","취소자","취소시각(UTC)","취소사유",
            "부가세 공제 검토","공제 검토 사유","승인번호","사업자등록번호","거래처과세유형","사업자상태","사업자조회일시(UTC)");

    static int column(Sheet sheet,String name) {
        for(Cell cell:sheet.getRow(3))if(cell.getCellType()==CellType.STRING&&name.equals(cell.getStringCellValue()))return cell.getColumnIndex();
        return -1;
    }
    private static int visibleColumns(List<String> headers) {
        int review=headers.indexOf("부가세 공제 검토");return review<0?headers.size():review;
    }

    /** 집계는 기장 완료 전표만 사용하며, 취소 원본은 별도 시트에 보존합니다. */
    public byte[] export(List<BookkeepingService.Entry> entries) throws IOException {
        try (var book = new XSSFWorkbook(); var output = new ByteArrayOutputStream()) {
            CellStyle header = book.createCellStyle();
            var font = book.createFont(); font.setBold(true); font.setColor(IndexedColors.WHITE.getIndex());
            header.setFont(font); header.setFillForegroundColor(IndexedColors.DARK_BLUE.getIndex());
            header.setFillPattern(FillPatternType.SOLID_FOREGROUND);header.setAlignment(HorizontalAlignment.CENTER);
            CellStyle money = book.createCellStyle(); money.setDataFormat(book.createDataFormat().getFormat("#,##0"));
            CellStyle date = book.createCellStyle(); date.setDataFormat(book.createDataFormat().getFormat("yyyy-mm-dd"));date.setAlignment(HorizontalAlignment.CENTER);
            var reviewStyles=VatReviewWorkbook.styles(book);
            var journal = sheet(book, "분개장", "기장 완료 전표만 포함 · 취소 전표 제외 · 원 단위 · 품명은 기장 당시 저장값 · 왼쪽 +로 사진 펼치기 · 오른쪽 +로 상세 열 펼치기",JOURNAL_HEADERS,header);
            var totals = new TreeMap<String,long[]>();
            int row = 4; long debit = 0, credit = 0;
            for (var entry : entries) {
                if (!entry.status().equals("POSTED")) continue;
                var review=VatDeductionReview.legacy(entry.vatReview());
                for (var line : entry.lines()) {
                    boolean dr = line.side().equals("차변");
                    write(journal, row++, List.of(entry.entryNumber(), LocalDate.parse(entry.entryDate()),LocalDate.parse(entry.receiptDate()),
                            entry.receiptTime(),entry.vendor(),line.account(),entry.memo(),productNames(entry),entry.vendorAddress(),dr ? line.amount() : 0L,dr ? 0L : line.amount(),entry.postedBy(),
                            review.label(),review.reason(),entry.approvalNumber(),entry.businessNumber(),
                            NtsBusinessLookup.taxLabel(entry.businessLookup()),NtsBusinessLookup.stateLabel(entry.businessLookup()),
                            NtsBusinessLookup.checkedAt(entry.businessLookup())),money,date);
                    journal.getRow(row-1).getCell(column(journal,"부가세 공제 검토")).setCellStyle(reviewStyles.get(review.code()));
                    long[] sum = totals.computeIfAbsent(line.account(), ignored -> new long[2]);
                    sum[dr ? 0 : 1] += line.amount();
                    if (dr) debit += line.amount(); else credit += line.amount();
                }
                if (photos.append(book, (org.apache.poi.xssf.usermodel.XSSFSheet) journal, row - 1,
                        column(journal, "거래일"), entry.imagePath())) row++;
            }
            journal.setAutoFilter(new CellRangeAddress(3,Math.max(3,row-1),0,JOURNAL_HEADERS.size()-1));
            writeTotal(journal,row+1,JOURNAL_HEADERS.size(),Map.of(column(journal,"차변(원)"),debit,column(journal,"대변(원)"),credit),money,date);
            var accounts = sheet(book,"계정별발생","활성 전표의 차변·대변 발생 합계 · 기초 잔액·매출·결산 미포함 · 잔액이나 재무제표가 아닙니다.",
                    List.of("계정과목","차변 발생액(원)","대변 발생액(원)"),header);
            row = 4;
            for (var entry : totals.entrySet()) write(accounts,row++,List.of(entry.getKey(),entry.getValue()[0],entry.getValue()[1]),money,date);
            accounts.setAutoFilter(new CellRangeAddress(3,Math.max(3,row-1),0,2));
            writeTotal(accounts,row+1,3,Map.of(1,debit,2,credit),money,date);
            var cancelled=sheet(book,"기장취소이력","취소 전표 원본·기장 당시 품명 보존 · 분개장·발생 합계에서 제외 · 오른쪽 +로 상세 열 펼치기",CANCEL_HEADERS,header);
            row = 4;
            for (var entry : entries) if (entry.status().equals("CANCELLED")) {
                var review=VatDeductionReview.legacy(entry.vatReview());
                write(cancelled,row++,List.of(entry.entryNumber(),LocalDate.parse(entry.entryDate()),LocalDate.parse(entry.receiptDate()),entry.receiptTime(),entry.vendor(),entry.memo(),productNames(entry),entry.vendorAddress(),entry.totalAmount(),
                        entry.postedBy(),entry.cancelledBy(),entry.cancelledAt(),entry.cancelReason(),review.label(),review.reason(),entry.approvalNumber(),
                        entry.businessNumber(),NtsBusinessLookup.taxLabel(entry.businessLookup()),
                        NtsBusinessLookup.stateLabel(entry.businessLookup()),NtsBusinessLookup.checkedAt(entry.businessLookup())),money,date);
                cancelled.getRow(row-1).getCell(column(cancelled,"부가세 공제 검토")).setCellStyle(reviewStyles.get(review.code()));
            }
            cancelled.setAutoFilter(new CellRangeAddress(3,Math.max(3,row-1),0,CANCEL_HEADERS.size()-1));
            VatReviewWorkbook.guide(book);
            TaxInvoiceWorkbook.add(book,entries.stream().map(e->new TaxInvoiceWorkbook.Source(e.entryNumber(),
                    "POSTED".equals(e.status())?"기장":"취소 · 집계 제외",e.expenseId(),e.vendor(),e.taxInvoice())).toList());
            format(book);
            collapseDetails(journal,visibleColumns(JOURNAL_HEADERS),JOURNAL_HEADERS.size()-1);
            collapseDetails(cancelled,visibleColumns(CANCEL_HEADERS),CANCEL_HEADERS.size()-1);
            book.setSheetHidden(book.getSheetIndex(cancelled),row==4);
            book.setSheetHidden(book.getSheetIndex("부가세검토안내"),true);
            if(book.getSheet("세금계산서품목")!=null)book.setSheetHidden(book.getSheetIndex("세금계산서품목"),true);
            book.setActiveSheet(0);book.setSelectedTab(0);
            book.write(output);
            return output.toByteArray();
        }
    }

    private Sheet sheet(Workbook book,String title,String note,List<String> headers,CellStyle style) {
        var sheet=book.createSheet(title);
        int visibleLast=visibleColumns(headers)-1;
        sheet.createRow(0).createCell(0).setCellValue(title);
        sheet.createRow(1).createCell(0).setCellValue(note);
        sheet.addMergedRegion(new CellRangeAddress(0,0,0,visibleLast));
        sheet.addMergedRegion(new CellRangeAddress(1,1,0,visibleLast));
        var row=sheet.createRow(3);
        for(int i=0;i<headers.size();i++) {
            String label=headers.get(i);var cell=row.createCell(i);cell.setCellValue(label);cell.setCellStyle(style);
            int width=22;
            if(label.equals("전표번호"))width=29;
            else if(label.equals("적요"))width=40;
            else if(label.equals("구입 품명"))width=44;
            else if(label.equals("공제 검토 사유"))width=70;
            else if(label.contains("사유")||label.contains("주소"))width=46;
            else if(label.equals("계정과목")||label.equals("거래처"))width=26;
            else if(label.equals("기장일")||label.equals("거래일"))width=14;
            else if(label.contains("(원)"))width=19;
            else if(label.equals("기장자")||label.equals("취소자"))width=16;
            sheet.setColumnWidth(i,width*256);
        }
        sheet.createFreezePane(2,4);sheet.setDisplayGridlines(false);
        sheet.setAutoFilter(new CellRangeAddress(3,3,0,headers.size()-1));
        sheet.getPrintSetup().setLandscape(true);sheet.getPrintSetup().setPaperSize(PrintSetup.A4_PAPERSIZE);
        sheet.getPrintSetup().setFitWidth((short)1);sheet.getPrintSetup().setFitHeight((short)0);sheet.setFitToPage(true);
        sheet.setRepeatingRows(new CellRangeAddress(3,3,-1,-1));sheet.getFooter().setRight("&P / &N");
        return sheet;
    }

    /** 입력 문구는 문자열로 저장하고, 날짜와 금액의 실제 셀 형식을 유지합니다. */
    private void write(Sheet sheet,int index,List<?> values,CellStyle money,CellStyle date) {
        var row=sheet.createRow(index);
        for(int i=0;i<values.size();i++) {
            var cell=row.createCell(i);Object value=values.get(i);
            if(value instanceof Number n){cell.setCellValue(n.doubleValue());cell.setCellStyle(money);}
            else if(value instanceof LocalDate d){cell.setCellValue(d.atStartOfDay());cell.setCellStyle(date);}
            else cell.setCellValue(Objects.toString(value,""));
        }
    }

    private void writeTotal(Sheet sheet,int row,int columns,Map<Integer,Long> amounts,CellStyle money,CellStyle date) {
        List<Object> values=new ArrayList<>(Collections.nCopies(columns,""));values.set(0,"합계");amounts.forEach(values::set);
        write(sheet,row,values,money,date);
    }

    /** 과거 전표를 현재 영수증 값으로 보완하면 당시 기록이 바뀌므로 미저장을 명시합니다. */
    private String productNames(BookkeepingService.Entry entry){
        return entry.productNames()==null?"기장 당시 품명 미저장":entry.productNames();
    }

    private void collapseDetails(Sheet sheet,int first,int last) {
        sheet.groupColumn(first,last);sheet.setColumnGroupCollapsed(first,true);
        for(int i=first;i<=last;i++)sheet.setColumnHidden(i,true);
    }

    /** 기본 셀·색상·금액 형식을 보존한 채 테두리를 적용하고 스타일을 재사용합니다. */
    private void format(Workbook book) {
        for(int i=0;i<book.getNumberOfFonts();i++){var f=book.getFontAt(i);f.setFontName("맑은 고딕");f.setFontHeightInPoints((short)10);}
        var bold=book.createFont();bold.setFontName("맑은 고딕");bold.setFontHeightInPoints((short)10);bold.setBold(true);
        var titleFont=book.createFont();titleFont.setFontName("맑은 고딕");titleFont.setFontHeightInPoints((short)14);titleFont.setBold(true);
        Map<String,CellStyle> styles=new HashMap<>();
        for(Sheet sheet:book) {
            boolean guide=sheet.getSheetName().equals("부가세검토안내");
            for(Row row:sheet) {
                if (row.getZeroHeight()) continue;
                boolean total=row.getCell(0)!=null&&row.getCell(0).getCellType()==CellType.STRING&&row.getCell(0).getStringCellValue().equals("합계");
                if(!guide&&row.getRowNum()<3){
                    var s=book.createCellStyle();s.setWrapText(true);s.setVerticalAlignment(VerticalAlignment.CENTER);
                    if(row.getRowNum()==0)s.setFont(titleFont);
                    row.getCell(0).setCellStyle(s);row.setHeightInPoints(row.getRowNum()==0?28:38);continue;
                }
                if(!guide)row.setHeightInPoints(row.getRowNum()==3?32:36);
                if(!guide&&row.getRowNum()>3&&sheet.getRow(3)!=null){
                    int products=column(sheet,"구입 품명");
                    Cell heading=products<0?null:sheet.getRow(3).getCell(products);
                    Cell names=products<0?null:row.getCell(products);
                    if(heading!=null&&"구입 품명".equals(heading.getStringCellValue())&&names!=null&&names.getCellType()==CellType.STRING)
                        row.setHeightInPoints(Math.min(120,Math.max(36,names.getStringCellValue().lines().count()*15+8)));
                }
                for(Cell cell:row) {
                    String key=cell.getCellStyle().getIndex()+":"+total;
                    CellStyle styled=styles.computeIfAbsent(key,ignored->{
                        var s=book.createCellStyle();s.cloneStyleFrom(cell.getCellStyle());
                        s.setBorderTop(BorderStyle.THIN);s.setBorderBottom(BorderStyle.THIN);s.setBorderLeft(BorderStyle.THIN);s.setBorderRight(BorderStyle.THIN);
                        s.setTopBorderColor(IndexedColors.GREY_25_PERCENT.getIndex());s.setBottomBorderColor(IndexedColors.GREY_25_PERCENT.getIndex());
                        s.setLeftBorderColor(IndexedColors.GREY_25_PERCENT.getIndex());s.setRightBorderColor(IndexedColors.GREY_25_PERCENT.getIndex());
                        s.setVerticalAlignment(VerticalAlignment.CENTER);s.setWrapText(true);
                        if(total){s.setFont(bold);s.setFillForegroundColor(IndexedColors.PALE_BLUE.getIndex());s.setFillPattern(FillPatternType.SOLID_FOREGROUND);}
                        return s;
                    });cell.setCellStyle(styled);
                }
            }
            if(!guide){
                int lastColumn=sheet.getSheetName().equals("계정별발생")?2:
                        sheet.getSheetName().equals("세금계산서품목")?sheet.getRow(3).getLastCellNum()-1:column(sheet,"부가세 공제 검토")-1;
                book.setPrintArea(book.getSheetIndex(sheet),0,lastColumn,0,sheet.getLastRowNum());
            }
        }
    }
}
