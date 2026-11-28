package com.example.billing.controller;

import com.example.billing.dto.ActiveUser;
import com.example.billing.repository.PaymentRepository;
import com.example.billing.repository.UserRepository;
import com.example.billing.repository.PlanRepository;
import static com.example.billing.repository.PlanFixture.stubPlan;
import com.example.billing.service.PaymentService;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import java.math.BigDecimal;
import java.util.List;
import static com.example.billing.repository.IssuedBillFixture.sampleBills;
import static com.example.billing.repository.IssuedBillFixture.stubBillStore;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.web.MockHttpSession;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import com.example.billing.model.User;
import java.util.UUID;
import org.slf4j.MDC;
import static org.assertj.core.api.Assertions.assertThat;

import com.example.billing.model.Bill;
import com.example.billing.repository.BillingRepository;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import static org.mockito.Mockito.doReturn;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
class BillControllerTests {
	private static final String PATH = "/api/v1/me/bills/{month}";

	@Autowired
	MockMvc mvc;

	@MockitoBean
	PlanRepository plans;

	@MockitoBean
	PaymentRepository payments;

	@MockitoBean
	PaymentService paymentService;

	@MockitoBean
	UserRepository users;

	@MockitoSpyBean
	BillingRepository repository;

	private static final String EMAIL = "alice@example.test";
	private static final String PASSWORD = "test-password";
	private static final String HASH = PasswordEncoderFactories.createDelegatingPasswordEncoder().encode(PASSWORD);

	@BeforeEach
	void enableTestAccount() {
		stubPlan(plans);
		stubAccount(true);
		bills = stubBillStore(repository, sampleBills(new tools.jackson.databind.json.JsonMapper()));
	}

	private List<Bill> bills;

	private void useBills(Bill... issued) {
		bills.clear();
		bills.addAll(List.of(issued));
	}

	private void stubAccount(boolean enabled) {
		var account = new User(1L, EMAIL, HASH, "CUST-001", "Alice", enabled, 1, "USER");
		doReturn(Optional.of(account)).when(users).findByEmail(EMAIL);
	}

	private MockHttpSession session;

	private MockHttpServletRequestBuilder login(String email, String password) throws Exception {
		var response = mvc.perform(get("/api/csrf")).andExpect(status().isOk())
				.andReturn().getResponse();
		var cookie = response.getCookie("XSRF-TOKEN");
		assertThat(cookie).isNotNull();
		var csrf = new tools.jackson.databind.json.JsonMapper().readTree(response.getContentAsString());
		return post("/api/login").cookie(cookie).param(csrf.get("parameterName").asString(), csrf.get("token").asString())
				.param("username", email).param("password", password);
	}

	private MockHttpServletRequestBuilder authenticatedGet(String path, Object... variables) throws Exception {
		if (session == null) {
			session = (MockHttpSession) mvc.perform(login(EMAIL, PASSWORD)).andExpect(redirectedUrl("/"))
					.andReturn().getRequest().getSession(false);
		}
		return get(path, variables).session(session);
	}

	@Test
	void checksBillGenerationPermissionFromCurrentSession() throws Exception {
		String access = "/api/me";
		mvc.perform(get(access)).andExpect(status().isUnauthorized());
		// An invalid month lets us verify the admin reaches the controller without issuing a bill.
		String generate = "/api/v1/bills/invalid/generate";
		String activeUsers = "/api/v1/users/active";
		String userPlans = "/api/v1/users/CUST-001/plans";
		mvc.perform(get(activeUsers)).andExpect(status().isUnauthorized());
		mvc.perform(get(userPlans)).andExpect(status().isUnauthorized());
		mvc.perform(post(generate)).andExpect(status().isUnauthorized());
		var cookie = mvc.perform(authenticatedGet(access)).andExpect(status().isOk())
				.andExpect(content().json("{\"permissions\":[]} ", org.springframework.test.json.JsonCompareMode.STRICT))
				.andReturn().getResponse().getCookie("XSRF-TOKEN");
		mvc.perform(get(activeUsers).session(session)).andExpect(status().isForbidden());
		mvc.perform(get(userPlans).session(session)).andExpect(status().isForbidden());
		mvc.perform(post(generate).session(session).cookie(cookie).header("X-XSRF-TOKEN", cookie.getValue()))
				.andExpect(status().isForbidden());

		var admin = new User(2L, "admin@example.test", HASH, "CUST-002", "Admin", true, 1, "USER, ADMIN");
		doReturn(Optional.of(admin)).when(users).findByEmail(admin.email());
		var adminLogin = mvc.perform(login(admin.email(), PASSWORD)).andExpect(redirectedUrl("/")).andReturn();
		var adminSession = (MockHttpSession) adminLogin.getRequest().getSession(false);
		var adminCookie = mvc.perform(get(access).session(adminSession)).andExpect(status().isOk())
				.andExpect(content().json("{\"permissions\":[\"BILL_GRANT\"]}", org.springframework.test.json.JsonCompareMode.STRICT))
				.andReturn().getResponse().getCookie("XSRF-TOKEN");
		doReturn(List.of(new ActiveUser("CUST-001", "Alice"))).when(users).findActiveUsers();
		mvc.perform(get(activeUsers).session(adminSession)).andExpect(status().isOk())
				.andExpect(content().json("[{\"userId\":\"CUST-001\",\"name\":\"Alice\"}]", org.springframework.test.json.JsonCompareMode.STRICT));
		mvc.perform(get(userPlans).session(adminSession)).andExpect(status().isOk())
				.andExpect(jsonPath("$[0].planId").value("PLAN-499"));
		mvc.perform(post(generate).contentType("application/json").content("{\"userId\":\"CUST-001\",\"planId\":\"PLAN-499\"}")
				.session(adminSession).cookie(adminCookie).header("X-XSRF-TOKEN", adminCookie.getValue()))
				.andExpect(status().isBadRequest());
	}

	@Test
	void rejectsInvalidCredentialsAndDisabledAccounts() throws Exception {
		mvc.perform(login(EMAIL, "wrong-password")).andExpect(redirectedUrl("/login?error"));
		mvc.perform(login("unknown@example.test", PASSWORD)).andExpect(redirectedUrl("/login?error"));
		stubAccount(false);
		mvc.perform(login(EMAIL, PASSWORD)).andExpect(redirectedUrl("/login?error"));
	}

	@Test
	void requiresSessionAndCsrfForPaymentsAndSupportsLogout() throws Exception {
		String path = "/api/v1/plans/PLAN-499";
		String payment = "/api/v1/bills/test/payments";
		var headers = new HttpHeaders();
		headers.setBasicAuth(EMAIL, PASSWORD);
		mvc.perform(get(path).headers(headers)).andExpect(status().isUnauthorized());
		mvc.perform(post(payment)).andExpect(status().isUnauthorized());
		var cookie = mvc.perform(authenticatedGet(path)).andExpect(status().isOk())
				.andReturn().getResponse().getCookie("XSRF-TOKEN");
		mvc.perform(post(payment).session(session)).andExpect(status().isForbidden());
		mvc.perform(post("/logout").session(session).cookie(cookie).header("X-XSRF-TOKEN", cookie.getValue()))
				.andExpect(redirectedUrl("/login?logout"));
		assertThat(session.isInvalid()).isTrue();
	}

	@Test
	void passesWebhookToPaymentServiceWithoutLogin() throws Exception {
		mvc.perform(post("/api/v1/payments/webhook").header("X-Razorpay-Signature", "signature")
						.content("{}")).andExpect(status().isNoContent());
		org.mockito.Mockito.verify(paymentService).webhook("{}", "signature");
	}

	@Test
	void assignsUniqueRequestIdsOnSuccessAndError() throws Exception {
		String supplied = UUID.randomUUID().toString();
		var success = mvc.perform(authenticatedGet("/api/v1/plans/PLAN-499").header("X-Request-ID", supplied))
				.andExpect(status().isOk()).andReturn().getResponse();
		var error = mvc.perform(authenticatedGet("/api/v1/plans/UNKNOWN").header("X-Request-ID", supplied))
				.andExpect(status().isNotFound()).andReturn().getResponse();
		String first = success.getHeader("X-Request-ID");
		String second = error.getHeader("X-Request-ID");
		assertThat(UUID.fromString(first).version()).isEqualTo(4);
		assertThat(UUID.fromString(second).version()).isEqualTo(4);
		assertThat(first).isNotEqualTo(supplied);
		assertThat(second).isNotIn(first, supplied);
		assertThat(MDC.get("requestId")).isNull();
	}

	@Test
	void returnsLatestRevisionAndPreviousAvailableMonth() throws Exception {
		var latest = issuedBill("CUST-001", "2026-10", 2);
		useBills(issuedBill("CUST-001", "2025-03"), latest, issuedBill("CUST-002", "2026-11"),
				issuedBill("CUST-001", "2026-10"));
		doReturn(true).when(payments).isPaid(latest.billId());
		mvc.perform(authenticatedGet("/api/v1/me/bills/latest")).andExpect(status().isOk())
				.andExpect(jsonPath("$.latestBill.billingMonth").value("2026-10"))
				.andExpect(jsonPath("$.latestBill.revision").value(2))
				.andExpect(jsonPath("$.latestBill.paymentStatus").value("PAID"))
				.andExpect(jsonPath("$.previousBill.billingMonth").value("2025-03"));
	}

	@Test
	void scopesLatestBillsToEachSignedInAccount() throws Exception {
		useBills(issuedBill("CUST-001", "2026-10"));
		mvc.perform(authenticatedGet("/api/v1/me/bills/latest")).andExpect(status().isOk())
				.andExpect(jsonPath("$.latestBill.billingMonth").value("2026-10"))
				.andExpect(jsonPath("$.previousBill").value(org.hamcrest.Matchers.nullValue()));
		var bob = new User(2L, "bob@example.test", HASH, "CUST-002", "Bob", true, 22, "USER");
		doReturn(Optional.of(bob)).when(users).findByEmail(bob.email());
		var bobSession = (MockHttpSession) mvc.perform(login(bob.email(), PASSWORD)).andExpect(redirectedUrl("/"))
				.andReturn().getRequest().getSession(false);
		mvc.perform(get("/api/v1/me/bills/latest").session(bobSession)).andExpect(status().isOk())
				.andExpect(jsonPath("$.latestBill").value(org.hamcrest.Matchers.nullValue()))
				.andExpect(jsonPath("$.previousBill").value(org.hamcrest.Matchers.nullValue()));
		useBills(issuedBill("CUST-001", "2026-10"), issuedBill("CUST-002", "2026-09"));
		mvc.perform(get("/api/v1/me/bills/latest").session(bobSession)).andExpect(status().isOk())
				.andExpect(jsonPath("$.latestBill.userId").value("CUST-002"))
				.andExpect(jsonPath("$.previousBill").value(org.hamcrest.Matchers.nullValue()));
	}

	@Test
	void honorsBillHistoryCount() throws Exception {
		String path = "/api/v1/me/bills/history";
		mvc.perform(authenticatedGet(path).param("count", "1").param("before", "2026-10").param("planId", "PLAN-499"))
				.andExpect(status().isOk()).andExpect(jsonPath("$.bills.length()").value(1))
				.andExpect(jsonPath("$.bills[0].billingMonth").value("2026-09"))
				.andExpect(jsonPath("$.nextBefore").value("2026-09"));
		mvc.perform(authenticatedGet(path).param("count", "12")).andExpect(status().isOk())
				.andExpect(jsonPath("$.bills.length()").value(12)).andExpect(jsonPath("$.nextBefore").value("2025-11"));
		mvc.perform(authenticatedGet(path).param("count", "12").param("before", "2026-01")).andExpect(status().isOk())
				.andExpect(jsonPath("$.bills.length()").value(12)).andExpect(jsonPath("$.nextBefore").doesNotExist());
		for (String invalid : List.of("0", "13", "abc")) {
			mvc.perform(authenticatedGet(path).param("count", invalid)).andExpect(status().isBadRequest());
		}
	}

	@Test
	void pagesIssuedHistoryNewestFirst() throws Exception {
		String path = "/api/v1/me/bills/history";
		mvc.perform(authenticatedGet(path)).andExpect(status().isOk())
				.andExpect(jsonPath("$.bills.length()").value(4))
				.andExpect(jsonPath("$.bills[0].cycleStart").value("2026-10-01"))
				.andExpect(jsonPath("$.bills[0].totalAmount").value(849))
				.andExpect(jsonPath("$.bills[0].breakdown.planFee").value(499))
				.andExpect(jsonPath("$.bills[0].breakdown.extraDataCharge").value(150))
				.andExpect(jsonPath("$.bills[0].breakdown.extraCallCharge").value(0))
				.andExpect(jsonPath("$.bills[0].breakdown.roamingCharge").value(200))
				.andExpect(jsonPath("$.nextBefore").value("2026-07"));
		mvc.perform(authenticatedGet(path).param("before", "2026-07")).andExpect(status().isOk())
				.andExpect(jsonPath("$.bills[0].billingMonth").value("2026-06"))
				.andExpect(jsonPath("$.bills[0].cycleStart").value("2026-06-01"))
				.andExpect(jsonPath("$.bills.length()").value(4));
		mvc.perform(authenticatedGet(path).param("before", "2025-03")).andExpect(status().isOk())
				.andExpect(jsonPath("$.bills.length()").value(2))
				.andExpect(jsonPath("$.nextBefore").doesNotExist());
	}

	@Test
	void returnsPlanAllowancesAndRates() throws Exception {
		mvc.perform(authenticatedGet("/api/v1/plans/PLAN-499")).andExpect(status().isOk())
				.andExpect(jsonPath("$.monthlyPlanFee").value(499))
				.andExpect(jsonPath("$.includedDataGb").value(12))
				.andExpect(jsonPath("$.includedCallMinutes").value(100))
				.andExpect(jsonPath("$.extraDataRatePerGb").value(50))
				.andExpect(jsonPath("$.extraCallRatePerMinute").value(2))
				.andExpect(jsonPath("$.roamingRatePerDay").value(100));
		mvc.perform(authenticatedGet("/api/v1/plans/UNKNOWN")).andExpect(status().isNotFound());
	}

	private Bill issuedBill(String userId, String month) {
		return issuedBill(userId, month, 1);
	}

	private Bill issuedBill(String userId, String month, int revision) {
		return new Bill("BILL-" + userId + "-" + month + "-R" + revision, userId, "PLAN-499",
				month, "INR", BigDecimal.TEN, "UNPAID", null, null, null, null, "ISSUED", null, null, null, revision);
	}

	@Test
	void returnsOlderBillByMonth() throws Exception {
		mvc.perform(authenticatedGet(PATH, "2025-01")).andExpect(status().isOk())
				.andExpect(jsonPath("$.billingMonth").value("2025-01"))
				.andExpect(jsonPath("$.totalAmount").value(499.0));
	}

	@Test
	void returnsOctoberBill() throws Exception {
		mvc.perform(authenticatedGet(PATH, "2026-10")).andExpect(status().isOk())
				.andExpect(jsonPath("$.billingMonth").value("2026-10"))
				.andExpect(jsonPath("$.currency").value("INR"))
				.andExpect(jsonPath("$.totalAmount").value(849.0))
				.andExpect(jsonPath("$.breakdown.roamingCharge").value(200.0))
				.andExpect(jsonPath("$.paymentStatus").value("UNPAID"));
	}

	@Test
	void returnsStructuredErrors() throws Exception {
		mvc.perform(authenticatedGet(PATH, "2026-13")).andExpect(status().isBadRequest()).andExpect(jsonPath("$.status").value(400));
		doReturn(Optional.empty()).when(repository).findIssuedBill("CUST-001", java.time.YearMonth.of(2026, 11));
		doReturn(Optional.empty()).when(repository).findUsageByUserIdAndMonth("CUST-001", null, java.time.YearMonth.of(2026, 11));
		mvc.perform(authenticatedGet(PATH, "2026-11")).andExpect(status().isNotFound()).andExpect(jsonPath("$.status").value(404));
	}
}
