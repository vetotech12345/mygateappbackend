package com.mygateapp.billing.service;

import com.mygateapp.billing.entity.BillPayment;
import com.mygateapp.billing.entity.BillReceipt;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.NumberFormat;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.GregorianCalendar;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDDocumentInformation;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;

/**
 * A maintenance payment receipt as a one-page A4 PDF, drawn from the receipt's snapshot (so the same receipt always
 * prints the same). Uses the standard Helvetica fonts, which only cover Western European characters: the rupee sign
 * is written "Rs." and characters the font lacks (Devanagari, for example) print as "?".
 */
public final class BillReceiptPdf {

    private static final Locale INDIA = Locale.forLanguageTag("en-IN");
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH);
    private static final DateTimeFormatter DATE_TIME = DateTimeFormatter.ofPattern("d MMM yyyy, h:mm a", Locale.ENGLISH);
    private static final DateTimeFormatter MONTH = DateTimeFormatter.ofPattern("MMMM yyyy", Locale.ENGLISH);

    private static final float MARGIN = 50;
    private static final float LABEL_WIDTH = 170;

    private BillReceiptPdf() {
    }

    public static byte[] render(BillReceipt r, ZoneId zone) {
        PDFont regular = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
        PDFont bold = new PDType1Font(Standard14Fonts.FontName.HELVETICA_BOLD);
        PDFont italic = new PDType1Font(Standard14Fonts.FontName.HELVETICA_OBLIQUE);
        try (PDDocument doc = new PDDocument()) {
            PDPage page = new PDPage(PDRectangle.A4);
            doc.addPage(page);
            float width = page.getMediaBox().getWidth();
            float right = width - MARGIN;
            try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                float y = page.getMediaBox().getHeight() - 60;

                // Society
                y = text(cs, bold, 18, MARGIN, y, r.getSocietyName(), right - MARGIN, 0.13f);
                y = text(cs, regular, 10, MARGIN, y - 4, r.getSocietyAddress(), right - MARGIN, 0.35f);
                y -= 12;
                rule(cs, MARGIN, right, y, 1.2f);

                // Title and number
                y -= 28;
                show(cs, bold, 14, MARGIN, y, "PAYMENT RECEIPT", 0.13f);
                String number = "Receipt No. " + r.getReceiptNumber();
                show(cs, bold, 10, right - width(bold, 10, number), y + 4, number, 0.13f);
                String date = "Date: " + DATE.format(r.getPaidAt().atZone(zone));
                show(cs, regular, 10, right - width(regular, 10, date), y - 10, date, 0.35f);
                y -= 34;

                // Amount band
                cs.setNonStrokingColor(0.94f, 0.96f, 0.98f);
                cs.addRect(MARGIN, y - 44, right - MARGIN, 56);
                cs.fill();
                show(cs, regular, 10, MARGIN + 12, y - 4, "Amount received", 0.35f);
                show(cs, bold, 20, MARGIN + 12, y - 30, "Rs. " + amount(r.getAmount()), 0.13f);
                String words = amountInWords(r.getAmount());
                text(cs, italic, 9, MARGIN + 220, y - 4, words, right - MARGIN - 232, 0.35f);
                y -= 70;

                // Details
                String payer = r.getPayerName() == null ? "Flat " + r.getFlatLabel()
                        : "Flat " + r.getFlatLabel() + " (" + r.getPayerName() + ")";
                y = row(cs, regular, MARGIN, y, right, "Received from", payer);
                y = row(cs, regular, MARGIN, y, right, "Towards",
                        "Maintenance for " + MONTH.format(r.getBillPeriod()) + ", bill " + r.getBillNumber());
                String method = method(r.getMethod()) + (r.getReference() == null ? "" : " (ref. " + r.getReference() + ")");
                y = row(cs, regular, MARGIN, y, right, "Paid by", method);
                y = row(cs, regular, MARGIN, y, right, "Paid on", DATE_TIME.format(r.getPaidAt().atZone(zone)));
                y = row(cs, regular, MARGIN, y, right, "Bill total", "Rs. " + amount(r.getBillTotal()));
                y = row(cs, regular, MARGIN, y, right, "Balance after this payment", "Rs. " + amount(r.getBalanceAfter()));
                y = row(cs, regular, MARGIN, y, right, "Received by",
                        r.getReceivedByName() == null ? "Online payment" : r.getReceivedByName());
                y -= 6;
                rule(cs, MARGIN, right, y, 0.5f);

                // Footer
                y -= 22;
                show(cs, italic, 9, MARGIN, y, "This is a computer-generated receipt and needs no signature.", 0.35f);
                show(cs, italic, 9, MARGIN, y - 13, "Issued " + DATE_TIME.format(r.getIssuedAt().atZone(zone)) + ".", 0.35f);
            }
            PDDocumentInformation info = doc.getDocumentInformation();
            info.setTitle(clean(regular, "Receipt " + r.getReceiptNumber()));
            info.setSubject(clean(regular, "Maintenance payment receipt, " + r.getSocietyName()));
            Calendar created = new GregorianCalendar(TimeZone.getTimeZone("UTC"));
            created.setTimeInMillis(r.getIssuedAt().toEpochMilli());
            info.setCreationDate(created);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            doc.save(out);
            return out.toByteArray();
        } catch (IOException ex) {
            throw new UncheckedIOException("Could not render the receipt PDF", ex);
        }
    }

    // ------------------------------------------------------------------ drawing

    /** A label and its value; the next row starts 24 pt below the value's last line, also when the value wraps. */
    private static float row(PDPageContentStream cs, PDFont font, float x, float y, float right, String label, String value)
            throws IOException {
        float valueSize = 11;
        show(cs, font, 10, x, y, label, 0.4f);
        float below = text(cs, font, valueSize, x + LABEL_WIDTH, y, value, right - x - LABEL_WIDTH, 0.1f);
        float lastLine = below + valueSize * 1.3f;
        return lastLine - 24;
    }

    /** Draws wrapped text; returns the baseline below the last line. */
    private static float text(PDPageContentStream cs, PDFont font, float size, float x, float y, String text, float maxWidth,
                              float gray) throws IOException {
        float lineHeight = size * 1.3f;
        for (String line : wrap(font, size, clean(font, text), maxWidth)) {
            show(cs, font, size, x, y, line, gray);
            y -= lineHeight;
        }
        return y;
    }

    private static void show(PDPageContentStream cs, PDFont font, float size, float x, float y, String text, float gray)
            throws IOException {
        cs.beginText();
        cs.setNonStrokingColor(gray, gray, gray);
        cs.setFont(font, size);
        cs.newLineAtOffset(x, y);
        cs.showText(clean(font, text));
        cs.endText();
    }

    private static void rule(PDPageContentStream cs, float from, float to, float y, float lineWidth) throws IOException {
        cs.setStrokingColor(0.8f, 0.82f, 0.85f);
        cs.setLineWidth(lineWidth);
        cs.moveTo(from, y);
        cs.lineTo(to, y);
        cs.stroke();
    }

    static List<String> wrap(PDFont font, float size, String text, float maxWidth) throws IOException {
        List<String> lines = new ArrayList<>();
        StringBuilder line = new StringBuilder();
        for (String word : text.split(" ")) {
            String candidate = line.isEmpty() ? word : line + " " + word;
            if (!line.isEmpty() && width(font, size, candidate) > maxWidth) {
                lines.add(line.toString());
                line = new StringBuilder(word);
            } else {
                line = new StringBuilder(candidate);
            }
        }
        if (!line.isEmpty()) {
            lines.add(line.toString());
        }
        return lines;
    }

    private static float width(PDFont font, float size, String text) throws IOException {
        return font.getStringWidth(clean(font, text)) / 1000 * size;
    }

    /** Only characters the font can draw: the rupee sign becomes "Rs.", anything else it lacks becomes "?". */
    static String clean(PDFont font, String text) {
        if (text == null) {
            return "";
        }
        String normalized = text.replace("₹", "Rs. ").replaceAll("[\\t\\r\\n\\u00A0]", " ");
        StringBuilder out = new StringBuilder();
        normalized.codePoints().forEach(cp -> {
            String ch = new String(Character.toChars(cp));
            try {
                font.encode(ch);
                out.append(ch);
            } catch (IllegalArgumentException | IOException ex) {
                out.append('?');
            }
        });
        return out.toString();
    }

    // ------------------------------------------------------------------ wording

    static String method(BillPayment.Method method) {
        return switch (method) {
            case UPI -> "UPI";
            case CASH -> "Cash";
            case CHEQUE -> "Cheque";
            case BANK_TRANSFER -> "Bank transfer";
            case ONLINE -> "Online payment";
        };
    }

    /** "4,250.00" with Indian digit grouping. */
    static String amount(BigDecimal value) {
        NumberFormat format = NumberFormat.getNumberInstance(INDIA);
        format.setMinimumFractionDigits(2);
        format.setMaximumFractionDigits(2);
        return format.format(value);
    }

    private static final String[] ONES = {"", "One", "Two", "Three", "Four", "Five", "Six", "Seven", "Eight", "Nine", "Ten",
            "Eleven", "Twelve", "Thirteen", "Fourteen", "Fifteen", "Sixteen", "Seventeen", "Eighteen", "Nineteen"};
    private static final String[] TENS = {"", "", "Twenty", "Thirty", "Forty", "Fifty", "Sixty", "Seventy", "Eighty", "Ninety"};

    /** "Rupees Four Thousand Two Hundred Fifty and Fifty Paise Only" (Indian numbering: lakh, crore). */
    public static String amountInWords(BigDecimal value) {
        BigDecimal scaled = value.setScale(2, RoundingMode.HALF_UP).abs();
        long rupees = scaled.longValue();
        int paise = scaled.remainder(BigDecimal.ONE).movePointRight(2).intValue();
        String words = rupees == 0 ? "Zero" : indian(rupees);
        return "Rupees " + words + (paise > 0 ? " and " + belowHundred(paise) + " Paise" : "") + " Only";
    }

    private static String indian(long n) {
        StringBuilder out = new StringBuilder();
        long crore = n / 10_000_000;
        long lakh = n / 100_000 % 100;
        long thousand = n / 1000 % 100;
        long hundred = n / 100 % 10;
        long rest = n % 100;
        if (crore > 0) {
            out.append(indian(crore)).append(" Crore ");
        }
        if (lakh > 0) {
            out.append(belowHundred((int) lakh)).append(" Lakh ");
        }
        if (thousand > 0) {
            out.append(belowHundred((int) thousand)).append(" Thousand ");
        }
        if (hundred > 0) {
            out.append(ONES[(int) hundred]).append(" Hundred ");
        }
        if (rest > 0) {
            out.append(belowHundred((int) rest));
        }
        return out.toString().trim();
    }

    private static String belowHundred(int n) {
        if (n < 20) {
            return ONES[n];
        }
        return n % 10 == 0 ? TENS[n / 10] : TENS[n / 10] + " " + ONES[n % 10];
    }
}
