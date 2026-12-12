package com.mygateapp.billing.controller;

import com.mygateapp.billing.dto.BillDtos;
import com.mygateapp.billing.dto.BillingDtos;
import com.mygateapp.billing.entity.BillPayment;
import com.mygateapp.billing.service.BillReceiptService;
import com.mygateapp.billing.service.BillingReportService;
import com.mygateapp.billing.service.BillingSettingsService;
import com.mygateapp.billing.service.MaintenanceBillService;
import com.mygateapp.common.dto.PageResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.time.LocalDate;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Advanced maintenance billing (V23): late fee policy and reminders, late fee waivers, receipts (JSON and PDF),
 * payment history, outstanding dues and reconciliation.
 */
@RestController
@RequestMapping("/api/v1/maintenance-bills")
@Tag(name = "Maintenance bills", description = "Monthly maintenance bills per flat and their payments")
public class BillingController {

    private static final String ADMIN = "hasAnyRole('SOCIETY_STAFF','SUPER_ADMIN')";
    private static final String RESIDENT_OR_ADMIN = "hasAnyRole('RESIDENT','SOCIETY_STAFF','SUPER_ADMIN')";

    private final BillingSettingsService settings;
    private final BillingReportService reports;
    private final BillReceiptService receipts;
    private final MaintenanceBillService bills;

    public BillingController(BillingSettingsService settings, BillingReportService reports, BillReceiptService receipts,
                             MaintenanceBillService bills) {
        this.settings = settings;
        this.reports = reports;
        this.receipts = receipts;
        this.bills = bills;
    }

    @GetMapping("/settings")
    @PreAuthorize(ADMIN)
    @Operation(summary = "Society office: the late fee policy and the bill reminder schedule (BILL_VIEW)")
    public BillingDtos.SettingsResponse settings() {
        return settings.get();
    }

    @PutMapping("/settings")
    @PreAuthorize(ADMIN)
    @Operation(summary = "Society office: change the late fee policy and the reminder schedule (BILL_SETTINGS_MANAGE). "
            + "Late fee changes apply to bills due on or after lateFeeEffectiveFrom, which cannot be in the past")
    public BillingDtos.SettingsResponse updateSettings(@Valid @RequestBody BillingDtos.UpdateSettingsRequest request) {
        return settings.update(request);
    }

    @PostMapping("/late-fees/{id}/waive")
    @PreAuthorize(ADMIN)
    @Operation(summary = "Society office: waive a late fee that is not paid yet (BILL_WAIVE). Returns the bill")
    public BillDtos.BillResponse waiveLateFee(@PathVariable UUID id,
                                              @Valid @RequestBody(required = false) BillDtos.WaiveRequest request) {
        return bills.waiveLateFee(id, request);
    }

    @GetMapping("/payments")
    @PreAuthorize(RESIDENT_OR_ADMIN)
    @Operation(summary = "Payment history, newest first: the caller's flats (the office sees all). from/to: society "
            + "dates, both included")
    public PageResponse<BillingDtos.PaymentHistoryItem> payments(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(required = false) BillPayment.Method method,
            @RequestParam(required = false) Integer page,
            @RequestParam(required = false) Integer size) {
        return reports.payments(from, to, method, page, size);
    }

    @GetMapping("/receipts/{id}")
    @PreAuthorize(RESIDENT_OR_ADMIN)
    @Operation(summary = "A payment receipt (residents of the flat, or the office)")
    public BillingDtos.ReceiptResponse receipt(@PathVariable UUID id) {
        return receipts.get(id);
    }

    @GetMapping("/receipts/{id}/pdf")
    @PreAuthorize(RESIDENT_OR_ADMIN)
    @Operation(summary = "A payment receipt as a PDF (residents of the flat, or the office)")
    public ResponseEntity<byte[]> receiptPdf(@PathVariable UUID id) {
        BillReceiptService.Pdf pdf = receipts.pdf(id);
        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_PDF)
                .cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(pdf.fileName()).build()
                        .toString())
                .header("X-Content-Type-Options", "nosniff")
                .body(pdf.content());
    }

    @GetMapping("/dues")
    @PreAuthorize(ADMIN)
    @Operation(summary = "Society office: outstanding dues per flat, largest first, with the totals (BILL_VIEW)")
    public BillingDtos.DuesResponse dues(@RequestParam(required = false) UUID towerId,
                                         @RequestParam(required = false) Integer page,
                                         @RequestParam(required = false) Integer size) {
        return reports.dues(towerId, page, size);
    }

    @GetMapping("/reconciliation")
    @PreAuthorize(ADMIN)
    @Operation(summary = "Society office: billing of a period (default: this month so far, at most 366 days): bills, "
            + "late fees, waivers, money collected per method, online payments and mismatches (BILL_VIEW)")
    public BillingDtos.ReconciliationResponse reconciliation(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return reports.reconciliation(from, to);
    }
}
