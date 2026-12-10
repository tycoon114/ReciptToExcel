package kr.local.receipts;

/** OCR engine boundary. Existing row DTOs are retained for PDF/parser compatibility. */
public interface ReceiptOcr {
    WindowsOcr.Result read(java.nio.file.Path image);
}
