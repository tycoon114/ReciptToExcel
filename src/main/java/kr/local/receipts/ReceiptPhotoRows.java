package kr.local.receipts;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.imageio.ImageIO;
import org.apache.poi.ss.usermodel.ClientAnchor;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.util.Units;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.apache.poi.xssf.usermodel.XSSFSheet;

/** 증빙을 별도 행에 넣어 거래 금액·집계 셀과 분리합니다. */
final class ReceiptPhotoRows {
    private final Path imageDirectory;

    ReceiptPhotoRows(String dataDirectory) {
        imageDirectory = dataDirectory == null ? null : Path.of(dataDirectory).resolve("images").toAbsolutePath().normalize();
    }

    boolean append(XSSFWorkbook book, XSSFSheet sheet, int transactionRow, int firstColumn, String imageName) {
        if (imageDirectory == null || imageName == null || imageName.isBlank()) return false;
        Path path = imageDirectory.resolve(imageName).normalize();
        if (!imageDirectory.equals(path.getParent()) || !Files.isRegularFile(path, java.nio.file.LinkOption.NOFOLLOW_LINKS))
            return false;

        byte[] bytes;
        int pictureType;
        int width;
        int height;
        try {
            bytes = Files.readAllBytes(path);
            try (var input = ImageIO.createImageInputStream(new ByteArrayInputStream(bytes))) {
                if (input == null) return false;
                var readers = ImageIO.getImageReaders(input);
                if (!readers.hasNext()) return false;
                var reader = readers.next();
                try {
                    pictureType = switch (reader.getFormatName().toLowerCase(java.util.Locale.ROOT)) {
                        case "png" -> Workbook.PICTURE_TYPE_PNG;
                        case "jpeg", "jpg" -> Workbook.PICTURE_TYPE_JPEG;
                        default -> -1;
                    };
                    if (pictureType == -1) return false;
                    reader.setInput(input);
                    int originalWidth = reader.getWidth(0);
                    int originalHeight = reader.getHeight(0);
                    double scale = Math.min(1, Math.min(640.0 / originalWidth, 480.0 / originalHeight));
                    width = Math.max(1, (int) (originalWidth * scale));
                    height = Math.max(1, (int) (originalHeight * scale));
                } finally {
                    reader.dispose();
                }
            }
        } catch (IOException e) {
            return false;
        }

        int detailIndex = transactionRow + 1;
        var row = sheet.createRow(detailIndex);
        row.setHeightInPoints((height + 16) * 0.75f);
        sheet.setRowSumsBelow(false);
        sheet.groupRow(detailIndex, detailIndex);
        row.setZeroHeight(true);
        // 요약 행이 위에 있는 월별 엑셀과 같은 방식으로 + 표시 위치를 지정합니다.
        sheet.getRow(transactionRow).getCTRow().setCollapsed(true);
        var anchor = book.getCreationHelper().createClientAnchor();
        anchor.setCol1(firstColumn);
        int endColumn = firstColumn;
        double endOffset = width + 4;
        while (endOffset >= sheet.getColumnWidthInPixels(endColumn)) {
            endOffset -= sheet.getColumnWidthInPixels(endColumn);
            endColumn++;
        }
        anchor.setCol2(endColumn);
        anchor.setRow1(detailIndex);
        anchor.setRow2(detailIndex);
        anchor.setDx1(Units.pixelToEMU(4));
        anchor.setDx2(Units.pixelToEMU((int) endOffset));
        anchor.setDy1(Units.pixelToEMU(8));
        anchor.setDy2(Units.pixelToEMU(height + 8));
        anchor.setAnchorType(ClientAnchor.AnchorType.MOVE_AND_RESIZE);
        int picture = book.addPicture(bytes, pictureType);
        sheet.createDrawingPatriarch().createPicture(anchor, picture);
        return true;
    }
}
