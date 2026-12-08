package com.styletrack.controller;

import com.styletrack.service.OnlinePaymentService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;
import org.springframework.http.ResponseEntity;

@RestController
@RequiredArgsConstructor
public class MockCheckoutController {

    private final OnlinePaymentService service;

    @GetMapping(value = "/mock-checkout/{token}", produces = "text/html;charset=UTF-8")
    public ResponseEntity<String> show(@PathVariable String token) {
        return page(token, false);
    }

    @PostMapping(value = "/mock-checkout/{token}", produces = "text/html;charset=UTF-8")
    public ResponseEntity<String> confirm(@PathVariable String token) {
        return page(token, true);
    }

    private ResponseEntity<String> page(String token, boolean confirm) {
        return ResponseEntity.ok()
                .header("Cache-Control", "no-store")
                .header("Referrer-Policy", "same-origin")
                .body(service.mockCheckout(token, confirm));
    }
}