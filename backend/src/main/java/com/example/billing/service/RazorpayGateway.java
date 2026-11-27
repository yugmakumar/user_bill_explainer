package com.example.billing.service;

import org.json.JSONObject;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import com.example.billing.model.Payment;
import com.razorpay.RazorpayClient;
import com.razorpay.RazorpayException;
import com.razorpay.Utils;

@Component
public class RazorpayGateway {
    private static final Logger log = LoggerFactory.getLogger(RazorpayGateway.class);

    private final String keyId;
    private final String secret;
    private final String webhookSecret;
    private RazorpayClient client;

    public RazorpayGateway(@Value("${razorpay.key-id}") String keyId,
            @Value("${razorpay.key-secret}") String secret,
            @Value("${razorpay.webhook-secret}") String webhookSecret) {
        this.keyId = keyId;
        this.secret = secret;
        this.webhookSecret = webhookSecret;
    }

    public String keyId() {
        return keyId;
    }

    synchronized RazorpayClient client() throws RazorpayException {
        if (keyId.isBlank() || secret.isBlank()) {
            log.error("Razorpay API credentials are missing");
            throw unavailable();
        }
        if (client == null) client = new RazorpayClient(keyId, secret);
        return client;
    }

    public String findOrCreateOrder(Payment payment) {
        try {
            log.info("Looking up Razorpay order paymentId={}", payment.paymentId());
            var orders = client().orders;
            var filter = new JSONObject().put("receipt", payment.receipt());
            for (var order : orders.fetchAll(filter)) {
                var data = order.toJson();
                if (payment.receipt().equals(data.optString("receipt"))) {
                    if (data.getLong("amount") != payment.amountInSubunits()
                            || !payment.currency().equals(data.getString("currency"))) {
                        log.error("Razorpay order amount or currency mismatch paymentId={}", payment.paymentId());
                        throw unavailable();
                    }
                    log.info("Reusing Razorpay order paymentId={}", payment.paymentId());
                    return data.getString("id");
                }
            }
            var request = filter.put("amount", payment.amountInSubunits()).put("currency", payment.currency());
            log.info("Requesting new Razorpay order paymentId={}", payment.paymentId());
            String orderId = orders.create(request).get("id");
            log.info("Razorpay order created paymentId={}", payment.paymentId());
            return orderId;
        } catch (RazorpayException ex) {
            log.warn("Razorpay order request failed paymentId={} sdkStatus={}", payment.paymentId(), ex.getStatusCode());
            throw unavailable();
        }
    }

    public JSONObject fetchPayment(String id) {
        try {
            var payment = client().payments.fetch(id).toJson();
            log.info("Fetched Razorpay payment details");
            return payment;
        } catch (RazorpayException ex) {
            log.warn("Razorpay payment lookup failed sdkStatus={}", ex.getStatusCode());
            throw unavailable();
        }
    }

    public void verifyCheckout(String orderId, String paymentId, String signature) {
        verify("checkout", orderId + "|" + paymentId, signature, secret);
    }

    public void verifyWebhook(String body, String signature) {
        verify("webhook", body, signature, webhookSecret);
    }

    private void verify(String source, String payload, String signature, String signingSecret) {
        if (signingSecret.isBlank()) {
            log.error("Razorpay {} signing secret is missing", source);
            throw unavailable();
        }
        try {
            if (Utils.verifySignature(payload, signature, signingSecret)) {
                log.info("Verified Razorpay {} signature", source);
                return;
            }
        } catch (RazorpayException ex) {
            log.warn("Razorpay {} signature verification failed", source);
            throw unavailable();
        }
        log.warn("Rejected invalid Razorpay {} signature", source);
        throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid Razorpay signature");
    }

    private ResponseStatusException unavailable() {
        return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Razorpay unavailable; retry the payment request");
    }
}
