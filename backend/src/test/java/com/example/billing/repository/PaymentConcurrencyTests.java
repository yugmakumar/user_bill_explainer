package com.example.billing.repository;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import com.example.billing.model.Bill;
import com.example.billing.model.User;
import com.example.billing.service.PaymentService;
import com.example.billing.service.UserDetailsServiceImpl;
import com.example.billing.service.PaymentServiceImpl;
import com.example.billing.service.RazorpayGateway;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

@EnabledIfEnvironmentVariable(named = "PAYMENT_TEST_JDBC_URL", matches = "jdbc:postgresql:.*")
class PaymentConcurrencyTests {
    // Use a dedicated test database. Each run owns a temporary schema.
    @Test
    void concurrentRequestsShareOneOrderAndCaptureOnce() throws Exception {
        var source = new DriverManagerDataSource(System.getenv("PAYMENT_TEST_JDBC_URL"));
        source.setUsername(System.getenv("PAYMENT_TEST_DB_USER"));
        source.setPassword(System.getenv("PAYMENT_TEST_DB_PASSWORD"));
        var jdbc = new JdbcTemplate(source);
        String schema = "payment_test_" + UUID.randomUUID().toString().replace("-", "");
        jdbc.execute("CREATE SCHEMA " + schema);
        try {
            source.setSchema(schema);
            jdbc.execute(Files.readString(Path.of("sql/payments.sql")));
            var repo = new PaymentRepository(JdbcClient.create(source));
            var bill = mock(Bill.class);
            when(bill.userId()).thenReturn("owner");
            when(bill.billId()).thenReturn("bill");
            when(bill.billStatus()).thenReturn("ISSUED");
            when(bill.totalAmount()).thenReturn(BigDecimal.TEN);
            when(bill.currency()).thenReturn("INR");
            var bills = mock(BillingRepository.class);
            when(bills.findBillById("bill")).thenReturn(Optional.of(bill));
            var gateway = mock(RazorpayGateway.class);
            when(gateway.findOrCreateOrder(any())).thenReturn("order_1");
            var users = mock(UserDetailsServiceImpl.class);
            when(users.getUserByEmail("owner@example.test")).thenReturn(
                new User(1L, "owner@example.test", null, "owner", null, true, 1, "USER"));
            var service = new PaymentServiceImpl(bills, repo, gateway,
                    new TransactionTemplate(new DataSourceTransactionManager(source)), users);
            var barrier = new CyclicBarrier(2);
            Callable<PaymentService.Checkout> start = () -> {
                barrier.await(5, TimeUnit.SECONDS);
                return service.start("owner@example.test", "bill");
            };
            try (var pool = Executors.newFixedThreadPool(2)) {
                var first = pool.submit(start);
                var second = pool.submit(start);
                assertThat(first.get(10, TimeUnit.SECONDS)).isEqualTo(second.get(10, TimeUnit.SECONDS));
            }
            verify(gateway).findOrCreateOrder(any());
            repo.capture("order_1", "pay_1", "upi");
            var timestamp = jdbc.queryForObject("SELECT paid_at FROM payments", java.sql.Timestamp.class);
            repo.capture("order_1", "pay_1", "upi");
            assertThat(jdbc.queryForObject("SELECT paid_at FROM payments", java.sql.Timestamp.class)).isEqualTo(timestamp);
            assertThat(repo.isPaid("bill")).isTrue();
            assertThat(service.start("owner@example.test", "bill").status()).isEqualTo("succeeded");
            verify(gateway).findOrCreateOrder(any());
        } finally {
            jdbc.execute("DROP SCHEMA " + schema + " CASCADE");
        }
    }
}
