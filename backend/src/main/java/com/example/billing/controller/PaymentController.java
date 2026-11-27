package com.example.billing.controller;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.userdetails.UserDetails;
import java.nio.charset.StandardCharsets;
import com.example.billing.service.PaymentService;
import org.json.JSONException;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1")
public class PaymentController {
    private final PaymentService paymentsService;

    public PaymentController(PaymentService payments) {
        this.paymentsService = payments;
    }

    @PostMapping("/bills/{billId}/payments")
    public PaymentService.Checkout start(@AuthenticationPrincipal UserDetails userDetails, @PathVariable String billId) {
        return paymentsService.start(userDetails.getUsername(), billId);
    }

    public record Confirmation(String razorpay_order_id, String razorpay_payment_id, String razorpay_signature) {}
    public record Result(String status) {}

    @PostMapping("/payments/confirm")
    public Result confirm(@AuthenticationPrincipal UserDetails userDetails, @RequestBody Confirmation confirmation) {
        if (confirmation.razorpay_order_id() == null || confirmation.razorpay_payment_id() == null
                || confirmation.razorpay_signature() == null)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Missing checkout confirmation fields");
        return new Result(paymentsService.confirm(userDetails.getUsername(), confirmation.razorpay_order_id(),
                confirmation.razorpay_payment_id(), confirmation.razorpay_signature()));
    }

    @PostMapping("/payments/webhook")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void webhook(@RequestBody byte[] body, @RequestHeader("X-Razorpay-Signature") String signature) {
        try {
            paymentsService.webhook(new String(body, StandardCharsets.UTF_8), signature);
        } catch (JSONException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid Razorpay event");
        }
    }
}
