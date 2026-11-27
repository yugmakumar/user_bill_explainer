package com.example.billing.service;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import com.example.billing.model.Bill;
import com.example.billing.model.User;
import com.example.billing.model.Payment;
import com.example.billing.repository.BillingRepository;
import com.example.billing.repository.PaymentRepository;
import org.json.JSONObject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionOperations;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class PaymentServiceTests {
    private final PaymentRepository payments = mock(PaymentRepository.class);
    private final BillingRepository bills = mock(BillingRepository.class);
    private final RazorpayGateway gateway = mock(RazorpayGateway.class);
    private final UserDetailsServiceImpl users = mock(UserDetailsServiceImpl.class);
    private final PaymentService service = new PaymentServiceImpl(bills, payments, gateway,
            TransactionOperations.withoutTransaction(), users);
    private final Payment pending = payment("pending", "order_1", null);
    private final Payment captured = payment("succeeded", "order_1", "pay_1");

    private Payment payment(String status, String order, String reference) {
        return new Payment(1, "bill", new BigDecimal("25.50"), "INR", status, order, reference);
    }

    @BeforeEach
    void setup() {
        when(users.getUserByEmail("owner@example.test")).thenReturn(
                new User(1L, "owner@example.test", null, "owner", null, true, 1, "USER"));
        var bill = mock(Bill.class);
        when(bill.userId()).thenReturn("owner");
        when(bill.billId()).thenReturn("bill");
        when(bill.billStatus()).thenReturn("ISSUED");
        when(bill.totalAmount()).thenReturn(pending.amount());
        when(bill.currency()).thenReturn("INR");
        when(bills.findBillById("bill")).thenReturn(Optional.of(bill));
        when(payments.byOrder("order_1")).thenReturn(Optional.of(pending));
    }

    @Test
    void rejectsAnotherUsersBillAndOrderBeforeProcessingPayment() {
        when(users.getUserByEmail("other@example.test")).thenReturn(
                new User(2L, "other@example.test", null, "other", null, true, 1, "USER"));
        assertThatThrownBy(() -> service.start("other@example.test", "bill")).hasMessageContaining("404");
        assertThatThrownBy(() -> service.confirm("other@example.test", "order_1", "pay_1", "signature"))
                .hasMessageContaining("404");
        verify(payments, never()).claim(any());
        verify(payments, never()).capture(anyString(), anyString(), anyString());
        verifyNoInteractions(gateway);
    }

    @Test
    void retriesAfterTimeoutUseTheSameReservedPaymentAndReceipt() {
        var reserved = payment("pending", null, null);
        when(payments.lockActivePayment("bill")).thenReturn(Optional.of(reserved), Optional.of(reserved), Optional.of(pending));
        when(gateway.findOrCreateOrder(reserved)).thenThrow(new RuntimeException("timeout")).thenReturn("order_1");
        assertThatThrownBy(() -> service.start("owner@example.test", "bill")).hasMessage("timeout");
        var recovered = service.start("owner@example.test", "bill");
        assertThat(recovered.amountInSubunits()).isEqualTo(2550);
        assertThat(service.start("owner@example.test", "bill")).isEqualTo(recovered);
        verify(payments).attachOrder(1, "order_1");
        verify(gateway, times(2)).findOrCreateOrder(reserved);
    }

    @Test
    void gatewayRecoversRemoteOrderByReceiptAfterLostResponse() throws Exception {
        var realGateway = spy(new RazorpayGateway("key", "secret", ""));
        var client = mock(com.razorpay.RazorpayClient.class);
        client.orders = mock(com.razorpay.OrderClient.class);
        doReturn(client).when(realGateway).client();
        var remote = new com.razorpay.Order(new JSONObject().put("id", "order_1")
                .put("receipt", pending.receipt()).put("amount", 2550).put("currency", "INR"));
        when(client.orders.fetchAll(any(JSONObject.class))).thenReturn(List.of(), List.of(remote));
        when(client.orders.create(any())).thenThrow(new com.razorpay.RazorpayException("response lost"));
        assertThatThrownBy(() -> realGateway.findOrCreateOrder(pending)).hasMessageContaining("503");
        assertThat(realGateway.findOrCreateOrder(pending)).isEqualTo("order_1");
        verify(client.orders).create(argThat(request -> pending.receipt().equals(request.getString("receipt"))
                && request.getLong("amount") == 2550));
    }

    @Test
    void succeededPaymentReturnsStoredCheckoutWithoutClaimOrLock() {
        when(payments.findSucceededByBillId("bill")).thenReturn(Optional.of(captured));
        var result = service.start("owner@example.test", "bill");
        assertThat(result.status()).isEqualTo("succeeded");
        assertThat(result.orderId()).isEqualTo("order_1");
        verify(payments, never()).claim(any());
        verify(payments, never()).lockActivePayment(anyString());
        verify(gateway, never()).findOrCreateOrder(any());
    }

    @Test
    void captureBetweenLookupAndLockReturnsSuccess() {
        when(payments.lockActivePayment("bill")).thenReturn(Optional.of(captured));
        assertThat(service.start("owner@example.test", "bill").status()).isEqualTo("succeeded");
        verify(gateway, never()).findOrCreateOrder(any());
    }

    private JSONObject details(String status) {
        return new JSONObject().put("id","pay_1").put("order_id","order_1").put("amount",2550)
                .put("currency","INR").put("status",status).put("method","upi");
    }

    @Test
    void authorizationDoesNotSettleAndAmountMismatchIsRejected() {
        when(gateway.fetchPayment("pay_1")).thenReturn(details("authorized"), details("captured").put("amount", 1));
        assertThat(service.confirm("owner@example.test", "order_1","pay_1","signature")).isEqualTo("pending");
        assertThatThrownBy(() -> service.confirm("owner@example.test", "order_1","pay_1","signature")).hasMessageContaining("409");
        verify(payments, never()).capture(anyString(), anyString(), anyString());
    }

    @Test
    void captureFollowedByRepeatedCheckoutReturnsSameSuccess() {
        when(payments.byOrder("order_1")).thenReturn(Optional.of(pending), Optional.of(captured), Optional.of(captured));
        when(gateway.fetchPayment("pay_1")).thenReturn(details("captured"));
        assertThat(service.confirm("owner@example.test", "order_1","pay_1","signature")).isEqualTo("succeeded");
        assertThat(service.confirm("owner@example.test", "order_1","pay_1","signature")).isEqualTo("succeeded");
        verify(payments).capture("order_1","pay_1","upi");
        verify(gateway, times(2)).verifyCheckout("order_1","pay_1","signature");
    }

    @Test
    void webhookAuthenticatesTheOriginalPayloadBeforeApplyingIt() throws Exception {
        var realGateway = new RazorpayGateway("key","checkout-secret","webhook-secret");
        var handler = new PaymentServiceImpl(bills, payments, realGateway, TransactionOperations.withoutTransaction(), users);
        var body = new JSONObject().put("event","payment.captured").put("payload",new JSONObject()
                .put("payment",new JSONObject().put("entity",details("captured")))).toString();
        String signature = com.razorpay.Utils.getHash(body, "webhook-secret");
        assertThatThrownBy(() -> handler.webhook(body + " ", signature)).hasMessageContaining("400");
        assertThatThrownBy(() -> realGateway.verifyCheckout("order_1","pay_1",signature)).hasMessageContaining("400");
        verify(payments, never()).capture(anyString(), anyString(), anyString());
        when(payments.byOrder("order_1")).thenReturn(Optional.of(pending), Optional.of(captured), Optional.of(captured));
        handler.webhook(body, signature);
        handler.webhook(body, signature);
        verify(payments).capture("order_1","pay_1","upi");
    }
}
