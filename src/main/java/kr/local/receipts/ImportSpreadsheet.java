package kr.local.receipts;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Element;

/** Opens Office workbooks and the local HTML tables some issuers download with an XLS suffix. */
final class ImportSpreadsheet {
    private static final int MAX_ROWS=100000,MAX_COLUMNS=1000,MAX_TABLES=100;
    private ImportSpreadsheet() {}

    static Workbook open(byte[] bytes) throws IOException {
        if(!html(bytes))return WorkbookFactory.create(new ByteArrayInputStream(bytes));
        return htmlWorkbook(bytes);
    }
    private static boolean html(byte[] bytes) {
        int length=Math.min(bytes.length,8192);
        String prefix;
        if(length>=2&&bytes[0]==(byte)0xff&&bytes[1]==(byte)0xfe)
            prefix=new String(bytes,0,length,StandardCharsets.UTF_16LE);
        else if(length>=2&&bytes[0]==(byte)0xfe&&bytes[1]==(byte)0xff)
            prefix=new String(bytes,0,length,StandardCharsets.UTF_16BE);
        else prefix=new String(bytes,0,length,StandardCharsets.UTF_8);
        prefix=prefix.replace("\ufeff","").stripLeading();
        return prefix.matches("(?is)^(?:<!doctype\\s+html\\b|<html\\b|<head\\b|<meta\\b|<table\\b|<!--).*");
    }
    private static Workbook htmlWorkbook(byte[] bytes) throws IOException {
        // Parse bytes locally; honor the BOM/meta charset without loading scripts, styles or external URLs.
        var document=Jsoup.parse(new ByteArrayInputStream(bytes),null,"");
        document.select("script,style,iframe,object").remove();
        var tables=document.select("table").stream()
                .filter(table->table.select("table").stream().noneMatch(child->child!=table)).toList();
        if(tables.isEmpty())throw ReceiptService.bad("HTML 형식의 XLS에서 표를 찾지 못했습니다. 원본 다운로드 파일을 확인해 주세요.");
        if(tables.size()>MAX_TABLES)throw ReceiptService.bad("HTML 엑셀은 표를 100개까지 등록할 수 있습니다.");
        var book=new XSSFWorkbook();
        try {
            int number=0;long totalCells=0;
            for(var table:tables){
                var sheet=book.createSheet("HTML 표 "+(++number));
                // Track occupied positions rather than repeating merged financial values on subsequent rows.
                var occupied=new HashMap<Integer,Integer>();int rowNumber=0;
                for(var source:table.select("tr")){
                    if(source.closest("table")!=table)continue;
                    if(rowNumber>=MAX_ROWS)throw ReceiptService.bad("엑셀은 표당 100,000행까지 등록할 수 있습니다.");
                    var row=sheet.createRow(rowNumber);int column=0;
                    for(var cell:source.children()){
                        if(!Set.of("td","th").contains(cell.normalName()))continue;
                        int across=span(cell,"colspan",MAX_COLUMNS),down=span(cell,"rowspan",MAX_ROWS);
                        while(column<MAX_COLUMNS&&occupied.getOrDefault(column,-1)>=rowNumber)column++;
                        if(column+across>MAX_COLUMNS||rowNumber+down>MAX_ROWS)
                            throw ReceiptService.bad("HTML 엑셀의 병합 영역이 행·열 제한을 초과했습니다.");
                        for(int offset=0;offset<across;offset++){
                            int target=column+offset;
                            if(occupied.getOrDefault(target,-1)>=rowNumber)
                                throw ReceiptService.bad("HTML 엑셀의 병합 영역이 겹칩니다. 원본 표를 확인해 주세요.");
                            occupied.put(target,rowNumber+down-1);
                        }
                        String text=cell.text().replace('\u00a0',' ').strip();
                        if(text.length()>32767)throw ReceiptService.bad("HTML 엑셀의 셀 내용이 너무 깁니다.");
                        row.createCell(column,CellType.STRING).setCellValue(text);
                        totalCells+=across;
                        if(totalCells>1000000)throw ReceiptService.bad("HTML 엑셀의 표가 너무 큽니다. 기간을 나누어 등록해 주세요.");
                        column+=across;
                    }
                    rowNumber++;
                }
            }
            return book;
        }catch(RuntimeException error){
            try{book.close();}catch(IOException closeError){error.addSuppressed(closeError);}
            throw error;
        }
    }
    private static int span(Element cell,String attribute,int maximum){
        String value=cell.attr(attribute).strip();
        if(value.isEmpty())return 1;
        try{int result=Integer.parseInt(value);if(result>=1&&result<=maximum)return result;}
        catch(NumberFormatException ignored){}
        throw ReceiptService.bad("HTML 엑셀의 "+attribute+" 병합 정보가 올바르지 않습니다.");
    }
}
