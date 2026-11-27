package com.example.billing.service;

import org.json.JSONException;
import org.springframework.web.server.ResponseStatusException;

/** Starts bill payments and processes checkout confirmations and capture notifications. */
public interface PaymentService {
    /**
     * Starts checkout for an issued bill with a positive balance. Reuses an existing
     * order or returns the completed payment if the bill has already been paid.
     *
     * @param billId the issued bill ID
     * @return the local payment status and checkout details
     * @throws ResponseStatusException if the bill is missing, the bill or payment details
     *         prevent checkout, or the gateway cannot supply an order
     */
    Checkout start(String email, String billId);

    /**
     * Verifies the checkout signature and checks capture with Razorpay. A repeat
     * confirmation for the same successful payment returns its stored status.
     *
     * @param orderId the Razorpay order ID
     * @param paymentId the Razorpay payment ID returned by checkout
     * @param signature the signature returned by checkout
     * @return the local payment status after confirmation
     * @throws ResponseStatusException if verification fails, the order is unknown,
     *         the payment details conflict, or the gateway is unavailable
     */
    String confirm(String email, String orderId, String paymentId, String signature);

    /**
     * Verifies the signature on the original webhook body and records matching payment
     * captures. Repeated capture notifications are safe to process. Other events are ignored.
     *
     * @param body the raw webhook request body
     * @param signature the Razorpay webhook signature
     * @throws ResponseStatusException if verification fails, the order is unknown,
     *         or the payment details conflict
     * @throws JSONException if the event cannot be parsed or required fields are missing
     */
    void webhook(String body, String signature);

    record Checkout(long paymentId, String orderId, long amountInSubunits, String currency,
            String status, String keyId) {}
}
