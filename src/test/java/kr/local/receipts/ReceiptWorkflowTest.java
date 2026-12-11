package kr.local.receipts;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.awt.image.BufferedImage;
import java.io.*;
import java.net.*;
import java.net.http.*;
import java.nio.file.*;
import java.util.*;

import javax.imageio.ImageIO;

/** 별도 임시 사진 폴더·메모리 DB·임의 포트에서 실제 HTTP 장부 흐름을 검증합니다. 운영 장부는 사용하지 않습니다. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ReceiptWorkflowTest {
    @TempDir static Path data;

    @DynamicPropertySource
    // 운영 설정 대신 임시 데이터와 메모리 DB를 쓰고 외부 AI·구글 연결을 끕니다.
    static void properties(DynamicPropertyRegistry p) {
        p.add("spring.datasource.url", () -> "jdbc:h2:mem:workflow;DB_CLOSE_DELAY=-1");
        p.add("app.data-dir", () -> data.toString());
        p.add("app.ollama-enabled", () -> "false");
        p.add("app.sheets-id", () -> "");
        p.add("app.sheets-credentials", () -> "");
    }

    @LocalServerPort int port;
    @Autowired ObjectMapper json;
    @MockitoBean WindowsOcr ocr;

    @BeforeEach
    // 테스트 기본 OCR를 가짜 응답으로 바꿔 Windows 설치 상태와 무관하게 업무 흐름을 검증합니다.
    void defaultOcr() {
        when(ocr.read(any())).thenReturn(new WindowsOcr.Result("", "OCR test double"));
    }

    final HttpClient http = HttpClient.newHttpClient();

    @Test
    // 일반 개발 실행은 관리 API를 노출하지 않고, 없는 아이콘 등은 실제 서버 장애와 구분합니다.
    void missingResourcesAndDisabledDesktopRoutesReturnNotFound() throws Exception {
        assertEquals(404,call("GET","/favicon.ico",null,null,false).statusCode());
        assertEquals(404,call("GET","/api/desktop/status",null,null,false).statusCode());
    }

    // 테스트 HTTP 요청을 만들며 출처와 전용 헤더를 조절하여 정상 요청과 차단 요청을 재현합니다.
    HttpResponse<byte[]> call(
            String method, String path, Object body, String origin, boolean header)
            throws Exception {
        var b = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path));
        if (header) b.header("X-Receipt-Client", "local-app");
        if (origin != null) b.header("Origin", origin);
        if (body == null) b.method(method, HttpRequest.BodyPublishers.noBody());
        else
            b.header("Content-Type", "application/json")
                    .method(
                            method,
                            HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)));
        return http.send(b.build(), HttpResponse.BodyHandlers.ofByteArray());
    }

    // 응답 바이트를 JSON으로 읽어 상태와 저장 필드를 검사하는 공통 도우미입니다.
    JsonNode tree(HttpResponse<byte[]> r) {
        return json.readTree(r.body());
    }

    @Test
    // 검토·확정·금액 검증·검색·엑셀 합계·삭제까지 장부의 전체 순서를 확인합니다.
    void reviewConfirmationFilteringExportAndDeletion() throws Exception {
        var draft = call("POST", "/api/expenses", null, null, true);
        assertEquals(200, draft.statusCode());
        long id = tree(draft).path("id").asLong();
        var x = new LinkedHashMap<String, Object>();
        x.put("receiptDate", "2026-10-19");
        x.put("vendor", "검증식당");
        x.put("category", "복리후생비");
        x.put("description", "직원 점심");
        x.put("amount", 22000);
        x.put("approvalNumber", "0".repeat(41));
        assertEquals(400, call("PUT", "/api/expenses/" + id, x, null, true).statusCode());
        x.put("approvalNumber", "00001234");
        x.put("supplyAmount", 20000);
        x.put("vatAmount", 2000);
        x.put("paymentMethod", "법인카드");
        x.put("approvalNumber", "00001234");
        x.put("ownerName", "테스트");
        x.put("department", "개발");
        x.put("note", "=HYPERLINK(\"https://example.com\",\"test\")");
        x.put("status", "CONFIRMED");
        x.put("version", 0);
        x.put("amount", 23000);
        assertEquals(400, call("PUT", "/api/expenses/" + id, x, null, true).statusCode());
        x.put("amount", 22000);
        assertEquals(200, call("PUT", "/api/expenses/" + id, x, null, true).statusCode());
        assertEquals(
                409,
                call("PUT", "/api/expenses/" + id, x, null, true).statusCode(),
                "Stale edit must not overwrite newer data");
        var list =
                tree(
                        call(
                                "GET",
                                "/api/expenses?month=2026-10&status=CONFIRMED&query="
                                        + URLEncoder.encode(
                                                "검증식당", java.nio.charset.StandardCharsets.UTF_8),
                                null,
                                null,
                                false));
        assertEquals(1, list.size());
        assertEquals(22000, list.get(0).path("amount").asInt());
        assertEquals("00001234", list.get(0).path("approvalNumber").asText());
        assertEquals(0, tree(call("GET", "/api/expenses?month=2026-09", null, null, false)).size());
        var export = call("GET", "/api/export.xlsx", null, null, false);
        assertEquals(200, export.statusCode());
        try (var book = new XSSFWorkbook(new ByteArrayInputStream(export.body()))) {
            assertEquals(3, book.getNumberOfSheets());
            var ledger = book.getSheet("지출장부");
            assertEquals(22000, ledger.getRow(4).getCell(ExcelExporter.column("총금액(원)")).getNumericCellValue());
            assertEquals(
                    org.apache.poi.ss.usermodel.CellType.STRING,
                    ledger.getRow(4).getCell(ExcelExporter.column("비고")).getCellType(),
                    "Receipt text must never become a formula");
            assertEquals(
                    22000,
                    book.getSheet("계정별집계")
                            .getRow(ReceiptAnalyzer.CATEGORIES.size() + 5)
                            .getCell(2)
                            .getNumericCellValue());
            assertNotNull(ledger.getPaneInformation());
            assertFalse(ledger.getDataValidations().isEmpty());
            assertEquals("승인번호",ledger.getRow(3).getCell(ExcelExporter.column("승인번호")).getStringCellValue());
            assertEquals("00001234",ledger.getRow(4).getCell(ExcelExporter.column("승인번호")).getStringCellValue());
            assertEquals("@",ledger.getRow(4).getCell(ExcelExporter.column("승인번호")).getCellStyle().getDataFormatString());
        }
        x.put("version", 1);
        x.put("status", "REVIEW");
        x.put("approvalNumber", "");
        assertEquals(200, call("PUT", "/api/expenses/" + id, x, null, true).statusCode());
        try (var book =
                new XSSFWorkbook(
                        new ByteArrayInputStream(
                                call("GET", "/api/export.xlsx", null, null, false).body()))) {
            assertEquals(
                    0,
                    book.getSheet("계정별집계")
                            .getRow(ReceiptAnalyzer.CATEGORIES.size() + 5)
                            .getCell(2)
                            .getNumericCellValue());
        }
        assertEquals(200, call("DELETE", "/api/expenses/" + id, null, null, true).statusCode());
    }

    @Test
    // 다른 출처나 전용 헤더 없는 변경 요청은 차단되는지 확인합니다.
    void localApiRejectsCrossOriginAndUnmarkedMutations() throws Exception {
        assertEquals(403, call("POST", "/api/expenses", null, null, false).statusCode());
        assertEquals(
                403,
                call("POST", "/api/expenses", null, "https://external.example", true).statusCode());
        assertEquals(400, call("POST", "/api/sheets/sync", null, null, true).statusCode());
    }

    @Test
    // 같은 파일의 중복 등록 방지와 이미지가 아닌 파일의 거절을 확인합니다.
    void realImageUploadDeduplicatesAndRejectsNonImage() throws Exception {
        var image = new BufferedImage(150, 150, BufferedImage.TYPE_INT_RGB);
        var g = image.createGraphics();
        g.setColor(java.awt.Color.WHITE);
        g.fillRect(0, 0, 150, 150);
        g.dispose();
        var out = new ByteArrayOutputStream();
        ImageIO.write(image, "png", out);
        var first = upload(out.toByteArray());
        assertEquals(200, first.statusCode());
        long id = tree(first).path("expense").path("id").asLong();
        assertFalse(tree(first).path("duplicate").asBoolean());
        var second = upload(out.toByteArray());
        assertTrue(tree(second).path("duplicate").asBoolean());
        assertEquals(id, tree(second).path("expense").path("id").asLong());
        assertEquals(
                200, call("GET", "/api/expenses/" + id + "/image", null, null, false).statusCode());
        assertEquals(400, upload("not an image".getBytes()).statusCode());
        assertEquals(200, call("DELETE", "/api/expenses/" + id, null, null, true).statusCode());
        assertFalse(
                Files.exists(
                        data.resolve("images")
                                .resolve(tree(first).path("expense").path("imagePath").asText())));
    }

    @Test
    // 사진 등록·중복·회전·재인식·선택값 삭제까지 승인번호가 문자열로 전달되는지 확인합니다.
    void approvalNumberSurvivesStorageAndRotationAndCanBeCleared() throws Exception {
        when(ocr.read(any())).thenReturn(new WindowsOcr.Result("예시식당\n합계 9000\n승인번호 00001234", ""));
        var image=new BufferedImage(43,67,BufferedImage.TYPE_INT_RGB);
        var bytes=new ByteArrayOutputStream();ImageIO.write(image,"png",bytes);
        var uploaded=tree(upload(bytes.toByteArray())).path("expense");long id=uploaded.path("id").asLong();
        try {
            assertEquals("00001234",uploaded.path("approvalNumber").asText());
            var duplicate=tree(upload(bytes.toByteArray()));assertTrue(duplicate.path("duplicate").asBoolean());
            assertEquals("00001234",duplicate.path("expense").path("approvalNumber").asText());
            var rotated=call("POST","/api/expenses/"+id+"/rotate",Map.of("version",0,"quarterTurns",1),null,true);
            assertEquals(200,rotated.statusCode());assertEquals("00001234",tree(rotated).path("approvalNumber").asText());
            when(ocr.read(any())).thenReturn(new WindowsOcr.Result("예시식당\n합계 9000\n승인번호 00005678", ""));
            var reread=call("POST","/api/expenses/"+id+"/reanalyze",Map.of("version",1,"hint","직원 식사"),null,true);
            assertEquals(200,reread.statusCode());assertEquals("00005678",tree(reread).path("approvalNumber").asText());
            var input=new ExpenseInput("2026-10-23","예시식당","복리후생비","직원 식사",9000L,null,null,
                    "카드","","","","CONFIRMED",2,null);
            var cleared=call("PUT","/api/expenses/"+id,input,null,true);assertEquals(200,cleared.statusCode());
            assertEquals("",tree(cleared).path("approvalNumber").asText());
        } finally { call("DELETE","/api/expenses/"+id,null,null,true); }
    }

    @Test
    // 촬영 방향 보정·수동 회전·이미지 버전 변경과 오래된 회전 요청의 거절을 확인합니다.
    void rotatedUploadsAndManualRotationUseVersionedImages() throws Exception {
        var input = new BufferedImage(120, 80, BufferedImage.TYPE_INT_RGB);
        var bytes = new ByteArrayOutputStream();
        ImageIO.write(input, "jpeg", bytes);
        var uploaded =
                tree(upload(ReceiptImagesTest.withOrientation(bytes.toByteArray(), 6)))
                        .path("expense");
        long id = uploaded.path("id").asLong();
        var before =
                ImageIO.read(
                        new ByteArrayInputStream(
                                call("GET", "/api/expenses/" + id + "/image", null, null, false)
                                        .body()));
        assertEquals(80, before.getWidth());
        assertEquals(120, before.getHeight());
        var rotated =
                call(
                        "POST",
                        "/api/expenses/" + id + "/rotate",
                        Map.of("version", 0, "quarterTurns", -1),
                        null,
                        true);
        assertEquals(200, rotated.statusCode());
        assertEquals(1, tree(rotated).path("version").asInt());
        var after =
                ImageIO.read(
                        new ByteArrayInputStream(
                                call("GET", "/api/expenses/" + id + "/image", null, null, false)
                                        .body()));
        assertEquals(120, after.getWidth());
        assertEquals(80, after.getHeight());
        assertEquals(
                409,
                call(
                                "POST",
                                "/api/expenses/" + id + "/rotate",
                                Map.of("version", 0, "quarterTurns", 1),
                                null,
                                true)
                        .statusCode());
        assertEquals(
                400,
                call(
                                "POST",
                                "/api/expenses/" + id + "/rotate",
                                Map.of("version", 1, "quarterTurns", 0),
                                null,
                                true)
                        .statusCode());
        assertEquals(200, call("DELETE", "/api/expenses/" + id, null, null, true).statusCode());
    }

    @Test
    // 재인식 후 사용자·비고·적요가 유지되고 확정 상태는 재검토로 돌아가는지 확인합니다.
    void reanalysisPreservesManualContextAndRequiresReviewAgain() throws Exception {
        var image = new BufferedImage(90, 110, BufferedImage.TYPE_INT_RGB);
        var bytes = new ByteArrayOutputStream();
        ImageIO.write(image, "png", bytes);
        long id = tree(upload(bytes.toByteArray())).path("expense").path("id").asLong();
        var edit =
                new ExpenseInput(
                        "2026-10-10",
                        "수정 거래처",
                        "복리후생비",
                        "직원 식사",
                        11000L,
                        10000L,
                        1000L,
                        "카드",
                        "사용자",
                        "부서",
                        "보존할 메모",
                        "CONFIRMED",
                        0, "");
        assertEquals(200, call("PUT", "/api/expenses/" + id, edit, null, true).statusCode());
        when(ocr.read(any()))
                .thenReturn(
                        new WindowsOcr.Result(
                                "[매장명] 테스트 불고기\n"
                                        + "2026-10-12\n"
                                        + "합 계 금 액 53,000\n"
                                        + "부가세 과세물품가액 48,184\n"
                                        + "부 가 세 4,816",
                                "test"));
        var response =
                call(
                        "POST",
                        "/api/expenses/" + id + "/reanalyze",
                        Map.of("version", 1, "hint", "직원 식사"),
                        null,
                        true);
        assertEquals(
                200,
                response.statusCode(),
                new String(response.body(), java.nio.charset.StandardCharsets.UTF_8));
        var result = tree(response);
        assertEquals("REVIEW", result.path("status").asText());
        assertEquals(53000, result.path("amount").asInt());
        assertEquals("보존할 메모", result.path("note").asText());
        assertEquals("직원 식사", result.path("description").asText());
        assertEquals("사용자", result.path("ownerName").asText());
        assertEquals(2, result.path("version").asInt());
        when(ocr.read(any())).thenReturn(new WindowsOcr.Result("", "unavailable"));
        assertEquals(
                400,
                call("POST", "/api/expenses/" + id + "/reanalyze", Map.of("version", 2), null, true)
                        .statusCode());
        assertEquals(200, call("DELETE", "/api/expenses/" + id, null, null, true).statusCode());
    }

    @Test
    // 과거 오분류의 도서 기본값이 재분석을 다시 오염시키지 않고 담당자 정보는 유지되는지 확인합니다.
    void reanalysisDoesNotReuseTheOldFalseBookDefaultAsAPurposeHint() throws Exception {
        String receipt = "BURGER KING\n수서점\n2026-10-17\n와퍼 세트\n결제금액 11,100";
        when(ocr.read(any())).thenReturn(new WindowsOcr.Result(receipt, "test"));
        var image = new BufferedImage(93, 117, BufferedImage.TYPE_INT_RGB);
        var bytes = new ByteArrayOutputStream();
        ImageIO.write(image, "png", bytes);
        var uploaded = tree(upload(bytes.toByteArray())).path("expense");
        long id = uploaded.path("id").asLong();
        // 이전 지점명 오분류가 기본 적요와 함께 저장된 검토 내역을 재현합니다.
        var legacy = new ExpenseInput("2026-10-17", "수서점", "도서인쇄비", "도서 구입",
                11100L, null, null, "카드", "직원", "개발부", "도서 구입", "REVIEW", 0, "");
        assertEquals(200, call("PUT", "/api/expenses/" + id, legacy, null, true).statusCode());
        var response = call("POST", "/api/expenses/" + id + "/reanalyze",
                Map.of("version", 1, "hint", "도서 구입"), null, true);
        assertEquals(200, response.statusCode());
        var corrected = tree(response);
        assertEquals("BURGER KING(수서점)", corrected.path("vendor").asText());
        assertEquals("복리후생비", corrected.path("category").asText());
        assertEquals("", corrected.path("description").asText());
        assertEquals("", corrected.path("note").asText());
        assertEquals("직원", corrected.path("ownerName").asText());
        assertEquals("개발부", corrected.path("department").asText());
        assertEquals("REVIEW", corrected.path("status").asText());
        assertEquals(200, call("DELETE", "/api/expenses/" + id, null, null, true).statusCode());
    }

    // 합성 사진을 multipart 요청으로 올려 실제 업로드 API 경로를 확인합니다.
    HttpResponse<byte[]> upload(byte[] bytes) throws Exception {
        String boundary = "receipt-test-boundary";
        var body = new ByteArrayOutputStream();
        body.write(
                ("--"
                                + boundary
                                + "\r\n"
                                + "Content-Disposition: form-data; name=\"file\";"
                                + " filename=\"receipt.png\"\r\n"
                                + "Content-Type: image/png\r\n\r\n")
                        .getBytes());
        body.write(bytes);
        body.write(("\r\n--" + boundary + "--\r\n").getBytes());
        return http.send(
                HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/receipts"))
                        .header("X-Receipt-Client", "local-app")
                        .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                        .POST(HttpRequest.BodyPublishers.ofByteArray(body.toByteArray()))
                        .build(),
                HttpResponse.BodyHandlers.ofByteArray());
    }

    private void createMonthlyFixture(String prefix,String date,String status,int amount)throws Exception {
        var created=call("POST","/api/expenses",null,null,true);assertEquals(200,created.statusCode());
        var draft=tree(created);Map<String,Object> input=new LinkedHashMap<>();
        input.put("receiptDate",date);input.put("vendor",prefix+"-"+amount);input.put("category","복리후생비");
        input.put("description","직원 간식");input.put("amount",amount);input.put("paymentMethod","현금");
        input.put("ownerName","");input.put("department","");input.put("note","");input.put("status",status);
        input.put("version",draft.path("version").asInt());
        var saved=call("PUT","/api/expenses/"+draft.path("id").asLong(),input,null,true);
        assertEquals(200,saved.statusCode(),new String(saved.body(),java.nio.charset.StandardCharsets.UTF_8));
    }

    private java.util.Set<Double> monthlyExportAmounts(byte[] bytes,String prefix)throws Exception {
        Set<Double> values=new HashSet<>();
        try(var book=new XSSFWorkbook(new ByteArrayInputStream(bytes))){
            var sheet=book.getSheet("지출장부");
            for(var row:sheet){
                if(row.getRowNum()<4)continue;
                var party=row.getCell(ExcelExporter.column("거래처"));
                if(party!=null&&party.getCellType()==org.apache.poi.ss.usermodel.CellType.STRING&&party.getStringCellValue().startsWith(prefix))
                    values.add(row.getCell(ExcelExporter.column("총금액(원)")).getNumericCellValue());
            }
        }
        return values;
    }

    @Test void monthlyAndUndatedViewsRemainSeparateAndExportsOnlyIncludeConfirmed()throws Exception {
        String prefix="month-scope-"+UUID.randomUUID();
        createMonthlyFixture(prefix,"2026-12-10","CONFIRMED",1100);
        createMonthlyFixture(prefix,"2026-11-10","CONFIRMED",2200);
        createMonthlyFixture(prefix,null,"REVIEW",3300);
        createMonthlyFixture(prefix,"2026-12-11","REVIEW",4400);
        String query=java.net.URLEncoder.encode(prefix,java.nio.charset.StandardCharsets.UTF_8);
        var december=tree(call("GET","/api/expenses?month=2026-12&query="+query,null,null,false));
        assertEquals(2,december.size());
        for(var row:december)assertTrue(row.path("receiptDate").asText().startsWith("2026-12"));
        var undated=tree(call("GET","/api/expenses?undated=true&month=2026-12&query="+query,null,null,false));
        assertEquals(1,undated.size());assertEquals(3300,undated.get(0).path("amount").asInt());
        assertTrue(undated.get(0).path("receiptDate").isNull());
        var count=call("GET","/api/expenses/undated-count?documentType=RECEIPT",null,null,false);
        assertEquals(200,count.statusCode());assertTrue(tree(count).path("count").asLong()>=1);
        var selected=call("GET","/api/export.xlsx?month=2026-12&query="+query,null,null,false);
        assertEquals(200,selected.statusCode());assertEquals(Set.of(1100d),monthlyExportAmounts(selected.body(),prefix));
        var all=call("GET","/api/export.xlsx?query="+query,null,null,false);
        assertEquals(200,all.statusCode());assertEquals(Set.of(1100d,2200d),monthlyExportAmounts(all.body(),prefix));
    }

}
