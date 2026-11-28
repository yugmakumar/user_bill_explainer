package com.example.billing.service;

import com.example.billing.repository.PaymentRepository;
import com.example.billing.repository.UserRepository;
import com.example.billing.repository.PlanRepository;
import static com.example.billing.repository.PlanFixture.stubPlan;
import com.example.billing.model.User;
import java.util.Optional;
import static com.example.billing.repository.IssuedBillFixture.stubBillStore;
import java.util.List;
import com.example.billing.model.Bill;
import java.time.Clock;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.NoSuchElementException;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import com.example.billing.repository.BillingRepositoryImpl;
import com.example.billing.model.MonthlyUsage;
import com.example.billing.model.BillingCycle;
import static org.mockito.Mockito.*;
import java.math.BigDecimal;
import org.springframework.jdbc.core.simple.JdbcClient;
import com.example.billing.repository.BillExplanationRepository.Attempt;
import com.example.billing.repository.InMemoryExplanationRepository;
import java.util.UUID;
import com.example.billing.repository.BillingRepository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class BillingServiceTests {
	private final UserRepository users = org.mockito.Mockito.mock(UserRepository.class);

	private BillingService service;
	private final ExplanationService explanationService = org.mockito.Mockito.mock(ExplanationService.class);
	private BillingRepository repository;
	private List<Bill> bills;
	private final InMemoryExplanationRepository explanationHistory = new InMemoryExplanationRepository();

	@BeforeEach
	void setUp() {
		var mapper = JsonMapper.builder().build();
		repository = spy(new BillingRepositoryImpl(mapper, mock(JdbcClient.class)));
		bills = stubBillStore(repository, List.of());
		stubUsage("CUST-001", 9, 1, 13, 125, 0);
		stubUsage("CUST-001", 10, 1, 15, 80, 2);
		stubUsage("CUST-002", 10, 22, 15, 75, 1);
		var plans = org.mockito.Mockito.mock(PlanRepository.class);
		stubPlan(plans);
		var clock = Clock.fixed(Instant.parse("2026-11-01T00:00:00Z"), ZoneId.of("Asia/Kolkata"));
		var alice = new User(1L, "alice@example.test", null, "CUST-001", "Alice", true, 1, "ADMIN");
		when(users.findByEmail(alice.email())).thenReturn(Optional.of(alice));
		when(users.findByUserId(alice.userId())).thenReturn(Optional.of(alice));
		service = new BillingServiceImpl(repository, plans, clock, explanationHistory, explanationService, org.mockito.Mockito.mock(PaymentRepository.class), new UserDetailsServiceImpl(users));
	}

	private void stubUsage(String userId, int monthNumber, int startDay, int data, int calls, int roaming) {
		var month = YearMonth.of(2026, monthNumber);
		var cycle = BillingCycle.endingIn(month, startDay);
		var usage = new MonthlyUsage(userId, "PLAN-499", month, BigDecimal.valueOf(data), calls, roaming,
				cycle.start(), cycle.end());
		doReturn(Optional.of(usage)).when(repository).findUsageByUserIdAndMonth(eq(userId), any(), eq(month));
	}

	private static Attempt attempt(String billId, String status, String piiStatus, String finishedAt, String text) {
		var time = Instant.parse(finishedAt);
		return new Attempt(UUID.randomUUID(), billId, "v1", "test", time, time, status, text, null,
				"omni-moderation-latest", piiStatus, "v1");
	}

	@Test
	void attachesLatestSuccessfulExplanationOnlyWhenReadingTheIssuedBill() {
		var month = YearMonth.of(2026, 10);
		service.generateBill("alice@example.test", "CUST-001", "PLAN-499", month);
		var bill = service.getBill("alice@example.test", month);
		assertThat(bill.explanation()).isNull();
		var original = List.copyOf(bills);
		explanationHistory.append(attempt(bill.billId(), "SUCCESS", "CLEAR", "2026-11-01T02:00:00Z", "Latest"));
		explanationHistory.append(attempt(bill.billId(), "SUCCESS", "CLEAR", "2026-11-01T01:00:00Z", "Earlier"));
		explanationHistory.append(attempt(bill.billId(), "FAILED", null, "2026-11-01T03:00:00Z", null));
		explanationHistory.append(attempt(bill.billId(), "SUCCESS", null, "2026-11-02T00:00:00Z", "Unchecked"));
		explanationHistory.append(attempt("another", "SUCCESS", "CLEAR", "2026-11-01T04:00:00Z", "Other bill"));
		assertThat(service.getBill("alice@example.test", month).explanation()).isEqualTo("Latest");
		assertThat(bills).isEqualTo(original);
	}

	@Test
	void calculatesBothMockBills() {
		var septemberMonth = YearMonth.of(2026, 9);
		service.generateBill("alice@example.test", "CUST-001", "PLAN-499", septemberMonth);
		var september = service.getBill("alice@example.test", septemberMonth);
		assertThat(september.breakdown().extraCallCharge()).isEqualByComparingTo("50");
		assertThat(september.breakdown().subtotal()).isEqualByComparingTo("599");
		assertThat(september.breakdown().cgst().amount()).isEqualByComparingTo("53.91");
		assertThat(september.breakdown().sgst().amount()).isEqualByComparingTo("53.91");
		assertThat(september.totalAmount()).isEqualByComparingTo("706.82");

		var octoberMonth = YearMonth.of(2026, 10);
		service.generateBill("alice@example.test", "CUST-001", "PLAN-499", octoberMonth);
		var october = service.getBill("alice@example.test", octoberMonth);
		assertThat(october.breakdown().extraDataCharge()).isEqualByComparingTo("150");
		assertThat(october.breakdown().extraCallCharge()).isZero();
		assertThat(october.breakdown().roamingCharge()).isEqualByComparingTo("200");
		assertThat(october.breakdown().extraData().quantity()).isEqualByComparingTo("3");
		assertThat(october.breakdown().extraData().unitRate()).isEqualByComparingTo("50");
		assertThat(october.breakdown().extraCalls().quantity()).isZero();
		assertThat(october.breakdown().extraCalls().unitRate()).isEqualByComparingTo("2");
		assertThat(october.breakdown().roaming().quantity()).isEqualByComparingTo("2");
		assertThat(october.breakdown().roaming().unitRate()).isEqualByComparingTo("100");
		assertThat(october.breakdown().subtotal()).isEqualByComparingTo("849");
		assertThat(october.breakdown().totalTax()).isEqualByComparingTo("152.82");
		assertThat(october.totalAmount()).isEqualByComparingTo("1001.82");
		assertThat(october.paymentStatus()).isEqualTo("UNPAID");
	}

	@Test
	void savesPlanTermsAndUsageWithTheIssuedBill() {
		var month = YearMonth.of(2026, 10);
		service.generateBill("alice@example.test", "CUST-001", "PLAN-499", month);
		var saved = repository.findIssuedBill("CUST-001", month).orElseThrow();

		org.mockito.Mockito.verify(explanationService).explain(saved);
		assertThat(saved.planTerms().monthlyPlanFee()).isEqualByComparingTo("499");
		assertThat(saved.planTerms().includedDataGb()).isEqualTo(12);
		assertThat(saved.planTerms().includedCallMinutes()).isEqualTo(100);
		assertThat(saved.planTerms().extraDataRatePerGb()).isEqualByComparingTo("50");
		assertThat(saved.planTerms().extraCallRatePerMinute()).isEqualByComparingTo("2");
		assertThat(saved.planTerms().roamingRatePerDay()).isEqualByComparingTo("100");
		assertThat(saved.usage().dataUsedGb()).isEqualByComparingTo("15");
		assertThat(saved.usage().callMinutesUsed()).isEqualTo(80);
		assertThat(saved.usage().roamingDays()).isEqualTo(2);
	}

	@Test
	void usesTheUsersBillingCycleStartDay() {
		var bob = new User(2L, "bob@example.test", null, "CUST-002", "Bob", true, 22, "USER");
		when(users.findByEmail(bob.email())).thenReturn(Optional.of(bob));
		when(users.findByUserId(bob.userId())).thenReturn(Optional.of(bob));
		var month = YearMonth.of(2026, 10);
		service.generateBill("alice@example.test", "CUST-002", "PLAN-499", month);
		assertThat(service.getBill("bob@example.test", month).cycleStart()).isEqualTo("2026-09-22");
	}

	@Test
	void reportsMissingUsageForAnExistingUser() {
		doReturn(Optional.empty()).when(repository).findUsageByUserIdAndMonth("CUST-001", "PLAN-499", YearMonth.of(2026, 11));
		assertThatThrownBy(() -> service.generateBill("alice@example.test", "CUST-001", "PLAN-499", YearMonth.of(2026, 11)))
				.isInstanceOf(NoSuchElementException.class);
	}
}
