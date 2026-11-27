package com.example.billing.repository;

import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import com.example.billing.model.Bill;
import com.example.billing.model.Payment;

@Repository
public class PaymentRepository {
    private static final String SELECT = """
            SELECT payment_id, bill_id, amount, currency, status, razorpay_order_id AS order_id, transaction_ref
            FROM payments
            """;
    private final JdbcClient db;

    public PaymentRepository(JdbcClient db) {
        this.db = db;
    }

    // Called outside the order creation transaction so the receipt survives a process crash.
    public void claim(Bill bill) {
        db.sql("""
                INSERT INTO payments (bill_id, amount, currency)
                VALUES (?, ?, ?) ON CONFLICT (bill_id) WHERE status IN ('pending', 'succeeded') DO NOTHING
                """).params(bill.billId(), bill.totalAmount(), bill.currency()).update();
    }

    public Optional<Payment> findSucceededByBillId(String billId) {
        return db.sql(SELECT + " WHERE bill_id = ? AND status = 'succeeded'")
                .param(billId).query(Payment.class).optional();
    }

    public Optional<Payment> lockActivePayment(String billId) {
        return db.sql(SELECT + " WHERE bill_id = ? AND status IN ('pending', 'succeeded') FOR UPDATE")
                .param(billId).query(Payment.class).optional();
    }

    public Optional<Payment> byOrder(String orderId) {
        return db.sql(SELECT + " WHERE razorpay_order_id = ?").param(orderId).query(Payment.class).optional();
    }

    public boolean isPaid(String billId) {
        return db.sql("SELECT EXISTS (SELECT 1 FROM payments WHERE bill_id = ? AND status = 'succeeded')")
                .param(billId).query(Boolean.class).single();
    }

    public void attachOrder(long id, String orderId) {
        db.sql("UPDATE payments SET razorpay_order_id = ? WHERE payment_id = ?")
                .params(orderId, id).update();
    }

    public void capture(String orderId, String paymentId, String method) {
        db.sql("""
                UPDATE payments SET status = 'succeeded', transaction_ref = ?, payment_method = ?, paid_at = now()
                WHERE razorpay_order_id = ? AND status = 'pending'
                """).params(paymentId, method, orderId).update();
    }
}
