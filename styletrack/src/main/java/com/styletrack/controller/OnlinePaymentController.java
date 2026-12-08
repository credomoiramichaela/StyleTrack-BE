package com.styletrack.controller;

import com.styletrack.dto.OnlinePaymentDto;
import com.styletrack.entity.enums.OnlinePaymentStatus;
import com.styletrack.service.OnlinePaymentService;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** Front-desk view of GCash / QR Ph payments made through PayMongo. */
@Tag(name = "Online payments")
@RestController
@RequestMapping("/api/online-payments")
@RequiredArgsConstructor
public class OnlinePaymentController {

    private final OnlinePaymentService onlinePaymentService;

    /** Latest 100 attempts, or every attempt for one booking. {@code status=NEEDS_REFUND} lists money to give back. */
    @GetMapping
    @PreAuthorize("hasAnyRole('SUPER_ADMIN','ADMIN','STYLIST')")
    public List<OnlinePaymentDto.StaffView> list(
            @RequestParam(required = false) OnlinePaymentStatus status,
            @RequestParam(required = false) Long appointmentId) {
        return onlinePaymentService.listForStaff(status, appointmentId);
    }

    @GetMapping("/options")
    @PreAuthorize("hasAnyRole('SUPER_ADMIN','ADMIN','STYLIST')")
    public OnlinePaymentDto.Options options() { return onlinePaymentService.options(); }

    @org.springframework.web.bind.annotation.PostMapping("/appointments/{id}")
    @PreAuthorize("hasAnyRole('SUPER_ADMIN','ADMIN','STYLIST')")
    public OnlinePaymentDto.Started start(@PathVariable Long id,
            @jakarta.validation.Valid @org.springframework.web.bind.annotation.RequestBody OnlinePaymentDto.PayRequest request) {
        return onlinePaymentService.start(id, request.getMethod());
    }

    @GetMapping("/appointments/{id}/status")
    @PreAuthorize("hasAnyRole('SUPER_ADMIN','ADMIN','STYLIST')")
    public OnlinePaymentDto.Status status(@PathVariable Long id) { return onlinePaymentService.status(id); }
    @PutMapping("/appointments/{id}/cancel-test")
    @PreAuthorize("hasAnyRole('SUPER_ADMIN','ADMIN','STYLIST')")
    public void cancelTest(@PathVariable Long id) { onlinePaymentService.cancelTestAttempt(id); }

    @GetMapping("/mode")
    @PreAuthorize("hasAnyRole('SUPER_ADMIN','ADMIN','STYLIST')")
    public java.util.Map<String, Boolean> mode() { return java.util.Map.of("mock", onlinePaymentService.mockMode()); }

}
