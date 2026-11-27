package com.example.billing.controller;

import com.example.billing.repository.PaymentRepository;
import com.example.billing.repository.UserRepository;
import com.example.billing.repository.PlanRepository;
import static com.example.billing.repository.PlanFixture.stubPlan;
import com.example.billing.model.User;
import java.util.Optional;
import java.util.List;
import com.example.billing.model.Bill;
import static com.example.billing.repository.IssuedBillFixture.stubBillStore;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.YearMonth;

import com.example.billing.model.BillingCycle;
import com.example.billing.repository.BillingRepositoryImpl;
import com.example.billing.model.MonthlyUsage;
import java.math.BigDecimal;
import org.springframework.jdbc.core.simple.JdbcClient;
import com.example.billing.repository.BillExplanationRepository;
import com.example.billing.repository.InMemoryExplanationRepository;
import com.example.billing.service.BillingServiceImpl;
import com.example.billing.service.UserDetailsServiceImpl;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolderStrategy;
import org.springframework.security.core.context.SecurityContextImpl;
import org.springframework.security.web.method.annotation.AuthenticationPrincipalArgumentResolver;
import com.example.billing.service.ExplanationService;
import com.example.billing.service.ExplanationServiceImpl;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class BillGenerationTests {
	private static final String BILLS = "/api/v1/me/bills";
	private static final String OCTOBER = BILLS + "/2026-10";


	private int roamingDays = 1;

	/** Issued bills, kept across apiAt calls like a database across restarts. */
	private List<Bill> bills = List.of();
	private final InMemoryExplanationRepository explanationHistory = new InMemoryExplanationRepository();

	private final ExplanationService explanations = mock(ExplanationService.class);

	private MockMvc apiAt(String instant) {
		return apiAt(instant, explanations);
	}

	private MockMvc apiAt(String instant, ExplanationService explanationService) {
		var mapper = JsonMapper.builder().build();
		var repository = spy(new BillingRepositoryImpl(mapper, mock(JdbcClient.class)));
		bills = stubBillStore(repository, bills);
		var month = YearMonth.of(2026, 10);
		var cycle = BillingCycle.endingIn(month, 22);
		var usage = new MonthlyUsage("CUST-002", "PLAN-499", month, BigDecimal.valueOf(15), 75, roamingDays,
				cycle.start(), cycle.end());
		doReturn(Optional.of(usage)).when(repository).findUsageByUserIdAndMonth("CUST-002", month);
		var plans = org.mockito.Mockito.mock(PlanRepository.class);
		stubPlan(plans);
		var clock = Clock.fixed(Instant.parse(instant), ZoneId.of("Asia/Kolkata"));
		var users = mock(UserRepository.class);
		var bob = new User(2L, "bob@example.test", null, "CUST-002", "Bob", true, 22, "USER");
		when(users.findByEmail(bob.email())).thenReturn(Optional.of(bob));
		var service = new BillingServiceImpl(repository, plans, clock, explanationHistory, explanationService, org.mockito.Mockito.mock(PaymentRepository.class), new UserDetailsServiceImpl(users));
		var principal = org.springframework.security.core.userdetails.User.withUsername(bob.email())
				.password("unused").roles("USER").build();
		var auth = new TestingAuthenticationToken(principal, null, "ROLE_USER");
		var strategy = mock(SecurityContextHolderStrategy.class);
		when(strategy.getContext()).thenReturn(new SecurityContextImpl(auth));
		var resolver = new AuthenticationPrincipalArgumentResolver();
		resolver.setSecurityContextHolderStrategy(strategy);
		return MockMvcBuilders.standaloneSetup(new BillController(service, explanationService))
				.setCustomArgumentResolvers(resolver).build();
	}

	@Test
	void generatesExplanationAfterIssuingAndSupportsExplicitRetries() throws Exception {
		String path = OCTOBER + "/explanation";
		apiAt("2026-10-21T18:29:59Z").perform(post(path)).andExpect(status().isConflict());
		verifyNoInteractions(explanations);
		var api = apiAt("2026-11-01T00:00:00Z");
		api.perform(post(OCTOBER + "/generate")).andExpect(status().isOk());
		api.perform(post(path)).andExpect(status().isNoContent()).andExpect(content().string(""));
		api.perform(post(path)).andExpect(status().isNoContent()).andExpect(content().string(""));
		verify(explanations, times(3)).explainIfMissing(any());
	}

	@Test
	void returnsServiceUnavailableWhenTheApiKeyIsMissing() throws Exception {
		var history = explanationHistory;
		var api = apiAt("2026-11-01T00:00:00Z", new ExplanationServiceImpl("", "test", Duration.ofSeconds(1), history));
		api.perform(post(OCTOBER + "/generate")).andExpect(status().isOk())
				.andExpect(jsonPath("$.billStatus").value("ISSUED"))
				.andExpect(jsonPath("$.explanationStatus").value("FAILED"));
		assertThat(history.attempts).hasSize(1);
		var attempt = history.attempts.get(0);
		assertThat(attempt.status()).isEqualTo("FAILED");
		assertThat(attempt.errorCode()).isEqualTo("MISSING_API_KEY");
		assertThat(attempt.model()).isEqualTo("test");
		assertThat(attempt.explanation()).isNull();
		api.perform(get(OCTOBER)).andExpect(status().isOk())
				.andExpect(jsonPath("$.explanation").value(org.hamcrest.Matchers.nullValue()));

		var now = Instant.now();
		history.append(new BillExplanationRepository.Attempt(java.util.UUID.randomUUID(), attempt.billId(),
				"v1", "test", now, now, "SUCCESS", "Your total is ₹749.", null, "omni-moderation-latest", "CLEAR", "v1"));
		api.perform(post(OCTOBER + "/explanation")).andExpect(status().isNoContent());
		assertThat(history.attempts).hasSize(2);
		api.perform(get(OCTOBER)).andExpect(status().isOk())
				.andExpect(jsonPath("$.explanation").value("Your total is ₹749."));
		api.perform(post(OCTOBER + "/generate")).andExpect(status().isOk())
				.andExpect(jsonPath("$.revision").value(2))
				.andExpect(jsonPath("$.explanationStatus").value("FAILED"));
		api.perform(get(OCTOBER)).andExpect(status().isOk())
				.andExpect(jsonPath("$.revision").value(2))
				.andExpect(jsonPath("$.explanation").value(org.hamcrest.Matchers.nullValue()));
		assertThat(history.attempts.get(2).billId()).isEqualTo(attempt.billId() + "-R2");
	}

	@Test
	void estimatesUntilMidnightAndRecalculatesCorrectedUsageAcrossRestarts() throws Exception {
		var open = apiAt("2026-10-21T18:29:59Z");
		open.perform(get(BILLS + "/latest")).andExpect(status().isOk()).andExpect(jsonPath("$.latestBill").value(org.hamcrest.Matchers.nullValue()));
		open.perform(get(OCTOBER)).andExpect(status().isOk())
				.andExpect(jsonPath("$.billStatus").value("ESTIMATE"))
				.andExpect(jsonPath("$.explanation").value(org.hamcrest.Matchers.nullValue()))
				.andExpect(jsonPath("$.paymentStatus").doesNotExist());
		open.perform(post(OCTOBER + "/generate")).andExpect(status().isConflict());
		assertThat(bills).isEmpty();

		var closed = apiAt("2026-10-21T18:30:00Z");
		closed.perform(get(OCTOBER)).andExpect(status().isConflict())
				.andExpect(jsonPath("$.code").value("BILL_NOT_ISSUED"));
		closed.perform(post(OCTOBER + "/generate")).andExpect(status().isOk())
				.andExpect(jsonPath("$.billId").value("BILL-2026-10-002"))
				.andExpect(jsonPath("$.revision").value(1)).andExpect(jsonPath("$.explanationStatus").value("SUCCESS"));
		closed.perform(get(BILLS + "/latest")).andExpect(status().isOk())
				.andExpect(jsonPath("$.latestBill.billingMonth").value("2026-10"));
		var original = bills.get(0);
		roamingDays++;
		var restarted = apiAt("2026-11-01T00:00:00Z");
		restarted.perform(post(OCTOBER + "/generate")).andExpect(status().isOk())
				.andExpect(jsonPath("$.billId").value("BILL-2026-10-002-R2"))
				.andExpect(jsonPath("$.revision").value(2));
		assertThat(bills.get(0)).isEqualTo(original);
		restarted.perform(get(BILLS + "/history")).andExpect(status().isOk())
				.andExpect(jsonPath("$.bills.length()").value(1))
				.andExpect(jsonPath("$.bills[0].totalAmount").value(849));
		restarted.perform(get(OCTOBER)).andExpect(status().isOk())
				.andExpect(jsonPath("$.billStatus").value("ISSUED"))
				.andExpect(jsonPath("$.cycleStart").value("2026-09-22"))
				.andExpect(jsonPath("$.cycleEnd").value("2026-10-21"))
				.andExpect(jsonPath("$.issuedAt").value("2026-11-01"))
				.andExpect(jsonPath("$.totalAmount").value(849));
	}

	@Test
	void calculatesCalendarMonthAndCrossYearCycles() {
		assertThat(BillingCycle.endingIn(YearMonth.of(2024, 2), 1).end().toString()).isEqualTo("2024-02-29");
		assertThat(BillingCycle.endingIn(YearMonth.of(2026, 1), 22).start().toString()).isEqualTo("2025-12-22");
	}
}
