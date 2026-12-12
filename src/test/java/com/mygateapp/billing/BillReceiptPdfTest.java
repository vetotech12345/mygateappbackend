package com.mygateapp.billing;

import static org.assertj.core.api.Assertions.assertThat;

import com.mygateapp.billing.entity.BillPayment;
import com.mygateapp.billing.entity.BillReceipt;
import com.mygateapp.billing.service.BillReceiptPdf;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.UUID;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Test;

/** The maintenance payment receipt PDF (V23): content, Indian amount in words, and text the standard fonts lack. */
class BillReceiptPdfTest {

    private static final ZoneId IST = ZoneId.of("Asia/Kolkata");

    private static BillReceipt receipt(String societyName, String payer) {
        BillReceipt r = new BillReceipt();
        r.setSocietyId(UUID.randomUUID());
        r.setPaymentId(UUID.randomUUID());
        r.setBillId(UUID.randomUUID());
        r.setFlatId(UUID.randomUUID());
        r.setReceiptNumber("GREENWOOD-MR-2026-1001");
        r.setIssuedAt(Instant.parse("2026-11-12T05:00:00Z"));
        r.setSocietyName(societyName);
        r.setSocietyAddress("12 MG Road, Near City Mall, Bengaluru, Karnataka 560001");
        r.setFlatLabel("A-101");
        r.setPayerName(payer);
        r.setBillNumber("GREENWOOD/2026-11/A-101");
        r.setBillPeriod(LocalDate.of(2026, 11, 1));
        r.setAmount(new BigDecimal("4250.00"));
        r.setCurrency("INR");
        r.setMethod(BillPayment.Method.UPI);
        r.setReference("UPI/261112/ab12cd34");
        r.setPaidAt(Instant.parse("2026-11-12T04:30:00Z"));
        r.setBillTotal(new BigDecimal("4350.00"));
        r.setBalanceAfter(new BigDecimal("100.00"));
        r.setReceivedByName("Tara Treasurer");
        return r;
    }

    private static String text(byte[] pdf) throws Exception {
        try (PDDocument document = Loader.loadPDF(pdf)) {
            assertThat(document.getNumberOfPages()).isEqualTo(1);
            return new PDFTextStripper().getText(document);
        }
    }

    @Test
    void theReceiptShowsWhatWasPaidForWhichFlatAndWhatIsLeft() throws Exception {
        byte[] pdf = BillReceiptPdf.render(receipt("Greenwood Residency", null), IST);
        assertThat(new String(pdf, 0, 5, StandardCharsets.US_ASCII)).isEqualTo("%PDF-");
        String text = text(pdf);
        assertThat(text).contains("Greenwood Residency", "PAYMENT RECEIPT", "Receipt No. GREENWOOD-MR-2026-1001",
                "Date: 12 Nov 2026", "Rs. 4,250.00", "Rupees Four Thousand Two Hundred Fifty Only", "Flat A-101",
                "Maintenance for November 2026", "GREENWOOD/2026-11/A-101", "UPI (ref. UPI/261112/ab12cd34)",
                "12 Nov 2026, 10:00 AM", "Rs. 4,350.00", "Rs. 100.00", "Tara Treasurer",
                "computer-generated receipt");
    }

    @Test
    void textTheStandardFontCannotDrawIsReplacedNotFatal() throws Exception {
        BillReceipt online = receipt("ग्रीनवुड Residency", "Ravi Kumar ₹");
        online.setReceivedByName(null);
        online.setMethod(BillPayment.Method.ONLINE);
        String text = text(BillReceiptPdf.render(online, IST));
        assertThat(text).contains("Residency", "Flat A-101 (Ravi Kumar Rs. )", "Online payment").doesNotContain("ग्र");
    }

    @Test
    void amountsAreWrittenOutInTheIndianNumberingSystem() {
        assertThat(BillReceiptPdf.amountInWords(new BigDecimal("4250"))).isEqualTo("Rupees Four Thousand Two Hundred Fifty Only");
        assertThat(BillReceiptPdf.amountInWords(new BigDecimal("4250.50")))
                .isEqualTo("Rupees Four Thousand Two Hundred Fifty and Fifty Paise Only");
        assertThat(BillReceiptPdf.amountInWords(new BigDecimal("100000"))).isEqualTo("Rupees One Lakh Only");
        assertThat(BillReceiptPdf.amountInWords(new BigDecimal("1001"))).isEqualTo("Rupees One Thousand One Only");
        assertThat(BillReceiptPdf.amountInWords(new BigDecimal("0.75"))).isEqualTo("Rupees Zero and Seventy Five Paise Only");
        assertThat(BillReceiptPdf.amountInWords(new BigDecimal("123456789")))
                .isEqualTo("Rupees Twelve Crore Thirty Four Lakh Fifty Six Thousand Seven Hundred Eighty Nine Only");
    }
}
