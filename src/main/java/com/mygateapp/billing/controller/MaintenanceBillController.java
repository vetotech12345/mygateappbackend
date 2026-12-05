package com.mygateapp.billing.controller;

import com.mygateapp.billing.dto.BillDtos;
import com.mygateapp.billing.service.MaintenanceBillService;
import com.mygateapp.common.dto.PageResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Maintenance bills: read-only for residents in the Flutter app; issued and settled by the society office. */
@RestController
@RequestMapping("/api/v1/maintenance-bills")
@Tag(name = "Maintenance bills", description = "Monthly maintenance bills per flat and their payments")
public class MaintenanceBillController {

    private static final String RESIDENT = "hasRole('RESIDENT')";
    private static final String ADMIN = "hasAnyRole('SOCIETY_STAFF','SUPER_ADMIN')";
    private static final String RESIDENT_OR_ADMIN = "hasAnyRole('RESIDENT','SOCIETY_STAFF','SUPER_ADMIN')";

    private final MaintenanceBillService bills;

    public MaintenanceBillController(MaintenanceBillService bills) {
        this.bills = bills;
    }

    @GetMapping("/summary")
    @PreAuthorize(RESIDENT)
    @Operation(summary = "The caller's flats: outstanding balance, overdue bills (unpaid after their due date) and next due date")
    public BillDtos.SummaryResponse summary() {
        return bills.summary();
    }

    @GetMapping
    @PreAuthorize(RESIDENT_OR_ADMIN)
    @Operation(summary = "Bills of the caller's flats (the society office sees all). DUE (default): not settled, oldest "
            + "due date first. PAID: paid or waived, newest period first")
    public PageResponse<BillDtos.BillResponse> list(@RequestParam(required = false) BillDtos.BillScope scope,
                                                    @RequestParam(required = false) Integer page,
                                                    @RequestParam(required = false) Integer size) {
        return bills.list(scope, page, size);
    }

    @GetMapping("/{id}")
    @PreAuthorize(RESIDENT_OR_ADMIN)
    public BillDtos.BillResponse get(@PathVariable UUID id) {
        return bills.get(id);
    }

    @PostMapping
    @PreAuthorize(ADMIN)
    @ResponseStatus(HttpStatus.CREATED)
    @Operation(summary = "Society office: issue a flat's bill for a month (period = first day). Tells the flat (MAINTENANCE_BILL)")
    public BillDtos.BillResponse issue(@Valid @RequestBody BillDtos.IssueBillRequest request) {
        return bills.issue(request);
    }

    @PostMapping("/{id}/payments")
    @PreAuthorize(ADMIN)
    @Operation(summary = "Society office: record a payment of up to the balance; the bill becomes PARTIALLY_PAID or PAID")
    public BillDtos.BillResponse recordPayment(@PathVariable UUID id,
                                               @Valid @RequestBody BillDtos.RecordPaymentRequest request) {
        return bills.recordPayment(id, request);
    }

    @PostMapping("/{id}/waive")
    @PreAuthorize(ADMIN)
    @Operation(summary = "Society office: waive what is left of an unsettled bill")
    public BillDtos.BillResponse waive(@PathVariable UUID id, @Valid @RequestBody(required = false) BillDtos.WaiveRequest request) {
        return bills.waive(id, request);
    }
}
