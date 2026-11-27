package com.example.billing.service;

import com.example.billing.model.Bill;
import com.example.billing.model.Payment;
import com.example.billing.repository.BillingRepository;
import com.example.billing.repository.PaymentRepository;
import org.json.JSONObject;
import org.json.JSONException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.web.server.ResponseStatusException;

@Service
public class PaymentServiceImpl implements PaymentService {
    private static final Logger log = LoggerFactory.getLogger(PaymentServiceImpl.class);

    private final UserDetailsServiceImpl users;
    private final BillingRepository bills;
    private final PaymentRepository payments;
    private final RazorpayGateway razorpayGateway;
    private final TransactionOperations transactions;

    public PaymentServiceImpl(BillingRepository bills, PaymentRepository payments,
            RazorpayGateway gateway, TransactionOperations transactions, UserDetailsServiceImpl users) {
        this.users = users;
        this.bills = bills;
        this.payments = payments;
        this.razorpayGateway = gateway;
        this.transactions = transactions;
    }

    @Override
    public Checkout start(String email, String billId) {
        log.info("Payment initiation started");
        try {
            var account = users.getUserByEmail(email);
            var bill = ownedBill(account.userId(), billId);
            if (!"ISSUED".equals(bill.billStatus()) || bill.totalAmount().signum() <= 0)
                throw conflict("Bill is not payable");
            var succeeded = payments.findSucceededByBillId(billId);
            if (succeeded.isPresent()) {
                var payment = succeeded.get();
                validatePaymentDetails(bill, payment);
                log.info("Returning completed payment paymentId={}", payment.paymentId());
                return checkout(payment, payment.orderId());
            }
            payments.claim(bill);
            var checkout = transactions.execute(tx -> prepare(bill));
            log.info("Checkout ready paymentId={} status={}", checkout.paymentId(), checkout.status());
            return checkout;
        } catch (RuntimeException ex) {
            logFailure("Payment initiation", ex);
            throw ex;
        }
    }

    private Bill ownedBill(String userId, String billId) {
        return bills.findBillById(billId)
                .filter(bill -> userId.equals(bill.userId()))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Issued bill not found"));
    }

    /**
     * Locks the active payment and resolves its checkout order inside the caller’s transaction.
     *
     * @param bill the issued bill being paid
     * @return checkout details for the locked payment
     */
    private Checkout prepare(Bill bill) {
        var payment = payments.lockActivePayment(bill.billId())
                .orElseThrow(() -> conflict("No active payment for this bill"));
        validatePaymentDetails(bill, payment);
        String orderId = payment.orderId();
        if (orderId == null && "pending".equals(payment.status())) {
            log.info("Resolving Razorpay order paymentId={}", payment.paymentId());
            orderId = razorpayGateway.findOrCreateOrder(payment);
            payments.attachOrder(payment.paymentId(), orderId);
        } else if (orderId != null) {
            log.info("Reusing stored order paymentId={}", payment.paymentId());
        }
        return checkout(payment, orderId);
    }

    /**
     * Checks that the payment matches the bill amount and currency.
     *
     * @param bill the issued bill
     * @param payment the stored payment
     * @throws ResponseStatusException if the amount or currency differs
     */
    private void validatePaymentDetails(Bill bill, Payment payment) {
        if (payment.amount().compareTo(bill.totalAmount()) != 0 || !payment.currency().equals(bill.currency()))
            throw conflict("Bill details differ from the original payment");
    }

    /**
     * Builds the checkout response from the local payment and gateway key ID.
     *
     * @param payment the stored payment
     * @param orderId the resolved gateway order ID
     * @return the details used by the checkout client
     */
    private Checkout checkout(Payment payment, String orderId) {
        return new Checkout(payment.paymentId(), orderId, payment.amountInSubunits(),
                payment.currency(), payment.status(), razorpayGateway.keyId());
    }

    @Override
    public String confirm(String email, String orderId, String paymentId, String signature) {
        log.info("Checkout confirmation started");
        try {
            var account = users.getUserByEmail(email);
            var payment = findOrder(orderId);
            ownedBill(account.userId(), payment.billId());
            razorpayGateway.verifyCheckout(payment.orderId(), paymentId, signature);
            if ("succeeded".equals(payment.status()) && paymentId.equals(payment.transactionRef())) {
                log.info("Repeated checkout confirmation paymentId={}", payment.paymentId());
                return "succeeded";
            }
            var details = razorpayGateway.fetchPayment(paymentId);
            if (!paymentId.equals(details.getString("id"))) throw conflict("Payment ID mismatch");
            return apply(payment, details);
        } catch (RuntimeException ex) {
            logFailure("Checkout confirmation", ex);
            throw ex;
        }
    }

    @Override
    public void webhook(String body, String signature) {
        log.info("Payment webhook started");
        try {
            razorpayGateway.verifyWebhook(body, signature);
            var event = new JSONObject(body);
            if ("payment.captured".equals(event.getString("event"))) {
                var details = event.getJSONObject("payload").getJSONObject("payment").getJSONObject("entity");
                apply(findOrder(details.getString("order_id")), details);
            } else {
                log.debug("Ignoring webhook event outside payment capture");
            }
        } catch (RuntimeException ex) {
            logFailure("Payment webhook", ex);
            throw ex;
        }
    }

    /**
     * Finds the local payment for a gateway order.
     *
     * @param orderId the Razorpay order ID
     * @return the stored payment
     * @throws ResponseStatusException if the order is unknown
     */
    private Payment findOrder(String orderId) {
        return payments.byOrder(orderId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Unknown Razorpay order"));
    }

    /**
     * Checks the order, amount, and currency before recording a confirmed capture.
     *
     * @param payment the stored payment
     * @param details the payment details received from Razorpay
     * @return the local payment status after processing the details
     */
    private String apply(Payment payment, JSONObject details) {
        if (!payment.orderId().equals(details.getString("order_id"))
                || !payment.currency().equals(details.getString("currency"))
                || payment.amountInSubunits() != details.getLong("amount")) throw conflict("Payment details mismatch");
        if (!"captured".equals(details.getString("status"))) {
            log.info("Capture unconfirmed paymentId={} localStatus={}", payment.paymentId(), payment.status());
            return payment.status();
        }
        String id = details.getString("id");
        if ("succeeded".equals(payment.status()) && id.equals(payment.transactionRef())) {
            log.info("Repeated capture notification paymentId={}", payment.paymentId());
            return "succeeded";
        }
        payments.capture(payment.orderId(), id, details.getString("method"));
        var stored = findOrder(payment.orderId());
        if (!id.equals(stored.transactionRef())) throw conflict("Order has a different payment");
        log.info("Capture confirmed paymentId={} status={}", stored.paymentId(), stored.status());
        return stored.status();
    }

    /**
     * Logs a payment failure while keeping sensitive request data out of the log.
     *
     * @param operation the operation that failed
     * @param ex the exception raised by the operation
     */
    private void logFailure(String operation, RuntimeException ex) {
        if (ex instanceof ResponseStatusException response) {
            log.warn("{} unsuccessful status={} reason={}", operation, response.getStatusCode().value(),
                    response.getReason());
        } else if (ex instanceof JSONException) {
            log.warn("{} received invalid payment data", operation);
        } else {
            // Database and provider exception messages can contain request data.
            log.error("{} failed exception={}", operation, ex.getClass().getSimpleName());
        }
    }

    /**
     * Creates an HTTP 409 payment error.
     *
     * @param message the reason for the conflict
     * @return the exception carrying that reason
     */
    private ResponseStatusException conflict(String message) {
        return new ResponseStatusException(HttpStatus.CONFLICT, message);
    }
}
