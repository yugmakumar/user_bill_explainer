package com.example.billing.model;

import java.math.BigDecimal;
import java.util.Currency;

public record Payment(long paymentId, String billId, BigDecimal amount, String currency,
        String status, String orderId, String transactionRef) {
    
    /** Returns the amount in the currency's smallest unit for Razorpay. For example, ₹25.50 is 2550 paise. */
    public long amountInSubunits() {
        int decimals = Currency.getInstance(currency).getDefaultFractionDigits();
        return amount.movePointRight(decimals).longValueExact();
    }

    public String receipt() {
        return "telcom_bill_" + paymentId;
    }
}
