package kr.local.receipts;

import org.apache.poi.ss.usermodel.*;
import org.apache.poi.ss.util.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.stereotype.Service;

import java.io.*;
import java.time.LocalDate;
import java.util.*;

/**
 * 검토 후 확정된 장부 또는 빈 입력 양식을 XLSX로 생성합니다.
 * 지출장부와 계정별집계가 같은 열 정의를 공유하며, 날짜·금액은 실제 엑셀 날짜·숫자로 저장합니다.
 */
@Service
public class ExcelExporter {

    private final ReceiptPhotoRows photos;

    public ExcelExporter() {
        this(null);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public ExcelExporter(@org.springframework.beans.factory.annotation.Value("${app.data-dir}") String dataDirectory) {
        photos = new ReceiptPhotoRows(dataDirectory);
    }

    // 이 순서를 바꾸면 values의 값 순서, 집계 수식의 열 참조, 구글 전송 범위도 함께 검토해야 합니다.
    public static final List<String> HEADERS =
            List.of(
                    "관리ID", "지출일자", "거래처", "부가세 공제 검토", "공제 검토 사유", "계정과목", "적요", "총금액(원)", "공급가액(원)", "부가세(원)", "결제수단",
                    "사용자", "부서", "비고", "검토상태", "분석방식", "원본파일명", "승인번호",
                    "사업자등록번호", "거래시간", "거래처과세유형", "사업자상태", "사업자조회일시(UTC)",
                    "증빙종류", "세금계산서번호", "공급받는자사업자번호", "공급받는자상호", "거래처주소");

    /** 구글 전송의 HEADERS·values 순서는 유지하고 XLSX 표시 순서만 분리합니다. */
    public static final List<String> XLSX_HEADERS=xlsxHeaders();
    public static final int PRODUCT_NAMES_COLUMN=column("구입 품명");
    public static final int LAST_COLUMN=XLSX_HEADERS.size()-1;
    private static List<String> xlsxHeaders() {
        var names=new ArrayList<>(HEADERS);
        names.remove("비고");names.remove("거래처주소");
        names.remove("거래시간");names.add(names.indexOf("지출일자")+1,"거래시간");
        int afterDescription=names.indexOf("적요")+1;
        names.add(afterDescription,"구입 품명");names.add(afterDescription+1,"거래처주소");
        names.add("비고");
        return List.copyOf(names);
    }
    public static int column(String name) {
        int index=XLSX_HEADERS.indexOf(name);
        if(index<0)throw new IllegalArgumentException("알 수 없는 장부 열입니다.");
        return index;
    }

    /** template이 참이면 200행 입력 양식을, 거짓이면 전달받은 내역의 장부와 집계를 생성합니다. */
    public byte[] export(List<Expense> expenses, boolean template) throws IOException {
        try (var book = new XSSFWorkbook();
                var out = new ByteArrayOutputStream()) {
            var summary = book.createSheet("계정별집계");
            var ledger = book.createSheet("지출장부");
            var reviewStyles=VatReviewWorkbook.styles(book);
            String categoryColumn=CellReference.convertNumToColString(column("계정과목"));
            String amountColumn=CellReference.convertNumToColString(column("총금액(원)"));
            CellStyle title = style(book, 18, true, "172A46", false),
                    header = style(book, 10, true, "FFFFFF", true),
                    text = style(book, 10, false, "172A46", false);
            // 숫자를 문자열로 꾸미지 않고 셀 표시 형식을 지정해야 정렬과 합산이 유지됩니다.
            CellStyle money = book.createCellStyle();
            money.cloneStyleFrom(text);
            money.setDataFormat(book.createDataFormat().getFormat("#,##0;[Red](#,##0);–"));
            CellStyle date = book.createCellStyle();
            date.cloneStyleFrom(text);
            date.setDataFormat(book.createDataFormat().getFormat("yyyy-mm-dd"));
            CellStyle editable = book.createCellStyle();
            editable.cloneStyleFrom(text);
            editable.setFont(font(book, 10, false, "1D4ED8"));
            // 승인번호 열은 빈 양식에 직접 입력할 때도 앞자리 0이 사라지지 않게 텍스트 서식을 사용합니다.
            CellStyle identifier = book.createCellStyle();
            identifier.cloneStyleFrom(template ? editable : text);
            identifier.setDataFormat(book.createDataFormat().getFormat("@"));
            for (String name : List.of("승인번호","사업자등록번호","거래시간","세금계산서번호","공급받는자사업자번호")) ledger.setDefaultColumnStyle(column(name), identifier);
            CellStyle wrap = book.createCellStyle();
            wrap.cloneStyleFrom(text);
            wrap.setWrapText(true);
            put(ledger, 0, 0, template ? "경비 지출장부 · 입력 양식" : "경비 지출장부", title);
            ledger.addMergedRegion(new CellRangeAddress(0, 0, 0, LAST_COLUMN));
            ledger.getRow(0).setHeightInPoints(34);
            put(
                    ledger,
                    1,
                    0,
                    "KRW · 부가세 공제 검토는 자동 제안이며 세무사 최종 확인 · "
                            + (template
                                    ? "파란 글씨 칸에 입력 · 미확인 세액은 빈칸 · 세액 합계는 입력값만 합산"
                                    : "확정 건 · 미확인 세액은 빈칸 · 영수증 사진은 해당 거래 왼쪽 +로 펼치기"),
                    text);
            ledger.addMergedRegion(new CellRangeAddress(1, 1, 0, LAST_COLUMN));
            for (int c = 0; c < XLSX_HEADERS.size(); c++) put(ledger, 3, c, XLSX_HEADERS.get(c), header);
            ledger.setColumnWidth(PRODUCT_NAMES_COLUMN,44*256);
            int[] widths = {10, 14, 24, 18, 70, 16, 34, 19, 19, 17, 15, 14, 16, 40, 14, 18, 32, 24, 22, 16, 40, 18, 28, 18, 30, 24, 28, 52};
            for (int c = 0; c < widths.length; c++) ledger.setColumnWidth(column(HEADERS.get(c)), widths[c] * 256);
            // POI 행 번호는 0부터, 수식의 엑셀 행 번호는 1부터 시작하므로 데이터 첫 행은 각각 4와 5입니다.
            int count = template ? 200 : Math.max(1, expenses.size());
            int nextRow = 4;
            for (int i = 0; i < count; i++) {
                int r = nextRow++;
                for (int c = 0; c < XLSX_HEADERS.size(); c++) put(ledger, r, c, "", template ? editable : text);
                ledger.getRow(r).setHeightInPoints(template ? 30 : 78);
                put(ledger,r,PRODUCT_NAMES_COLUMN,i<expenses.size()?expenses.get(i).productNames():"",wrap);
                for (String name : List.of("총금액(원)","공급가액(원)","부가세(원)")) ledger.getRow(r).getCell(column(name)).setCellStyle(money);
                ledger.getRow(r).getCell(1).setCellStyle(date);
                for (String name : List.of("적요","비고","공제 검토 사유")) ledger.getRow(r).getCell(column(name)).setCellStyle(wrap);
                for (String name : List.of("승인번호","사업자등록번호","거래시간","세금계산서번호","공급받는자사업자번호")) ledger.getRow(r).getCell(column(name)).setCellStyle(identifier);
                ledger.getRow(r).getCell(column("거래처주소")).setCellStyle(wrap);
                if (i < expenses.size()) {
                    Expense e = expenses.get(i);
                    ledger.getRow(r).getCell(column("부가세 공제 검토")).setCellStyle(reviewStyles.get(e.vatReview().code()));
                    var values = values(e);
                    for (int c = 0; c < HEADERS.size(); c++) {
                        var cell = ledger.getRow(r).getCell(column(HEADERS.get(c)));
                        Object v = values.get(c);
                        if (c == 1 && e.receiptDate() != null)
                            cell.setCellValue(LocalDate.parse(e.receiptDate()).atStartOfDay());
                        else if (v instanceof Number n) cell.setCellValue(n.doubleValue());
                        // OCR나 사용자가 입력한 상호·메모는 수식이 아니라 문자열 셀로 기록합니다.
                        else cell.setCellValue(Objects.toString(v, ""));
                    }
                    if (!template && photos.append(book, ledger, r, column("계정과목"), e.imagePath())) nextRow++;
                }
            }
            // 금액·공급가액·부가세는 입력된 값만 합산하며 미확인 세액을 추정해서 채우지 않습니다.
            int lastExcel = nextRow;
            int total = nextRow + 1;
            put(ledger, total, column("적요"), "합계", header);
            for (String name : List.of("총금액(원)","공급가액(원)","부가세(원)")) {
                int c=column(name);
                var cell = put(ledger, total, c, "", money);
                cell.setCellFormula(
                        "SUM("
                                + CellReference.convertNumToColString(c)
                                + "5:"
                                + CellReference.convertNumToColString(c)
                                + lastExcel
                                + ")");
            }
            ledger.setAutoFilter(new CellRangeAddress(3, nextRow - 1, 0, LAST_COLUMN));
            ledger.createFreezePane(4, 4);
            // 빈 양식을 엑셀에서 직접 입력할 때도 앱과 같은 계정과목·결제수단 목록을 사용합니다.
            var validation = ledger.getDataValidationHelper();
            for (var spec :
                    List.of(
                            Map.entry(column("계정과목"), ReceiptAnalyzer.CATEGORIES),
                            Map.entry(column("결제수단"), ReceiptAnalyzer.PAYMENTS))) {
                var constraint =
                        validation.createExplicitListConstraint(
                                spec.getValue().toArray(String[]::new));
                var rule =
                        validation.createValidation(
                                constraint,
                                new CellRangeAddressList(
                                        4, Math.max(203, count + 3), spec.getKey(), spec.getKey()));
                rule.setShowErrorBox(true);
                rule.createErrorBox("입력 확인", "목록의 값을 선택해 주세요.");
                ledger.addValidationData(rule);
            }
            put(summary, 0, 0, "경비 지출 집계", title);
            summary.addMergedRegion(new CellRangeAddress(0, 0, 0, 2));
            summary.getRow(0).setHeightInPoints(34);
            put(
                    summary,
                    1,
                    0,
                    "단위: 원 · "
                            + (template
                                    ? "지출장부 입력값을 합산합니다."
                                    : "확정된 " + expenses.size() + "건 · 지출장부와 같은 범위입니다."),
                    text);
            summary.addMergedRegion(new CellRangeAddress(1, 1, 0, 2));
            put(summary, 3, 0, "계정과목", header);
            put(summary, 3, 1, "건수", header);
            put(summary, 3, 2, "총금액(원)", header);
            // 분류 개수에서 집계 범위를 계산하여 도서인쇄비처럼 분류가 늘어도 합계에서 빠지지 않게 합니다.
            for (int i = 0; i < ReceiptAnalyzer.CATEGORIES.size(); i++) {
                int r = i + 4;
                put(summary, r, 0, ReceiptAnalyzer.CATEGORIES.get(i), text);
                put(summary, r, 1, "", money)
                        .setCellFormula(
                                "COUNTIF('지출장부'!$"+categoryColumn+"$5:$"+categoryColumn+"$" + lastExcel + ",A" + (r + 1) + ")");
                put(summary, r, 2, "", money)
                        .setCellFormula(
                                "SUMIF('지출장부'!$"+categoryColumn+"$5:$"+categoryColumn+"$"
                                        + lastExcel
                                        + ",A"
                                        + (r + 1)
                                        + ",'지출장부'!$"+amountColumn+"$5:$"+amountColumn+"$"
                                        + lastExcel
                                        + ")");
                summary.getRow(r).setHeightInPoints(26);
            }
            int summaryTotal = ReceiptAnalyzer.CATEGORIES.size() + 5;
            int lastCategory = ReceiptAnalyzer.CATEGORIES.size() + 4;
            put(summary, summaryTotal, 0, "합계", header);
            put(summary, summaryTotal, 1, "", money)
                    .setCellFormula("SUM(B5:B" + lastCategory + ")");
            put(summary, summaryTotal, 2, "", money)
                    .setCellFormula("SUM(C5:C" + lastCategory + ")");
            put(
                    summary,
                    summaryTotal + 3,
                    0,
                    "기준: Microsoft 경비 보고서의 날짜·금액·분류·증빙 구조를 바탕으로 재구성",
                    text);
            summary.addMergedRegion(new CellRangeAddress(summaryTotal + 3, summaryTotal + 3, 0, 5));
            put(
                    summary,
                    summaryTotal + 4,
                    0,
                    "https://excel.cloud.microsoft/create/en/expense-report-templates/",
                    text);
            summary.addMergedRegion(new CellRangeAddress(summaryTotal + 4, summaryTotal + 4, 0, 5));
            summary.setColumnWidth(0, 26 * 256);
            summary.setColumnWidth(1, 14 * 256);
            summary.setColumnWidth(2, 24 * 256);
            summary.createFreezePane(0, 4);
            for (var sheet : List.of(summary, ledger)) {
                sheet.setDisplayGridlines(false);
                sheet.setFitToPage(true);
                sheet.getPrintSetup().setLandscape(true);
                sheet.getPrintSetup().setFitWidth((short) 1);
                sheet.getPrintSetup().setFitHeight((short) 0);
            }
            // 열자마자 집계 값이 보이도록 수식 캐시를 계산한 뒤 파일 바이트를 만듭니다.
            VatReviewWorkbook.guide(book);
            TaxInvoiceWorkbook.add(book,expenses.stream().map(e->new TaxInvoiceWorkbook.Source("지출장부","확정",e.id(),e.vendor(),e.taxInvoice())).toList());
            ExpenseWorkbookLayout.apply(book,ledger,summary,template);
            book.getCreationHelper().createFormulaEvaluator().evaluateAll();
            book.write(out);
            return out.toByteArray();
        }
    }

    /** 엑셀과 구글 전송이 공유하는 열의 순서입니다. 누락된 값은 이후 출력 단계에서 빈칸으로 바꿉니다. */
    public static List<Object> values(Expense e) {
        return Arrays.asList(
                e.id(),
                e.receiptDate(),
                e.vendor(),
                e.vatReview().label(), e.vatReview().reason(),
                e.category(),
                e.description(),
                e.amount(),
                e.supplyAmount(),
                e.vatAmount(),
                e.paymentMethod(),
                e.ownerName(),
                e.department(),
                e.note(),
                e.status().equals("CONFIRMED") ? "확정" : "검토 대기",
                e.analysisSource(),
                e.imagePath() == null ? "" : e.originalName(),
                e.approvalNumber(), e.businessNumber(), e.receiptTime(), NtsBusinessLookup.taxLabel(e.businessLookup()),
                NtsBusinessLookup.stateLabel(e.businessLookup()), NtsBusinessLookup.checkedAt(e.businessLookup()),
                e.taxInvoice()==null?"영수증":"세금계산서", e.taxInvoice()==null?"":e.taxInvoice().issueNumber(),
                e.taxInvoice()==null?"":e.taxInvoice().buyerBusinessNumber(),e.taxInvoice()==null?"":e.taxInvoice().buyerName(),e.vendorAddress());
    }

    /** 내보낸 문서에서 사용할 한글 글꼴·크기·색상을 생성합니다. */
    private static Font font(Workbook b, int size, boolean bold, String hex) {
        var f = b.createFont();
        f.setFontName("맑은 고딕");
        f.setFontHeightInPoints((short) size);
        f.setBold(bold);
        ((org.apache.poi.xssf.usermodel.XSSFFont) f)
                .setColor(
                        new org.apache.poi.xssf.usermodel.XSSFColor(
                                java.awt.Color.decode("#" + hex), null));
        return f;
    }

    /** 글꼴·수직 정렬·제목 배경을 묶어 재사용할 셀 스타일을 만듭니다. */
    private static CellStyle style(
            Workbook b, int size, boolean bold, String color, boolean filled) {
        var s = b.createCellStyle();
        s.setFont(font(b, size, bold, color));
        s.setVerticalAlignment(VerticalAlignment.CENTER);
        if (filled) {
            ((org.apache.poi.xssf.usermodel.XSSFCellStyle) s)
                    .setFillForegroundColor(
                            new org.apache.poi.xssf.usermodel.XSSFColor(
                                    java.awt.Color.decode("#172A46"), null));
            s.setFillPattern(FillPatternType.SOLID_FOREGROUND);
        }
        return s;
    }

    /** 필요한 행을 만들고 셀의 값과 스타일을 지정하는 공통 도우미입니다. */
    private static Cell put(Sheet s, int r, int c, String value, CellStyle style) {
        var row = s.getRow(r);
        if (row == null) row = s.createRow(r);
        var cell = row.createCell(c);
        cell.setCellValue(value);
        cell.setCellStyle(style);
        return cell;
    }
}
