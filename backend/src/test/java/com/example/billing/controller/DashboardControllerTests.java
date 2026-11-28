package com.example.billing.controller;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import com.example.billing.dto.DashboardResponse.DashboardBillSummary;
import com.example.billing.model.TelecomPlan;
import com.example.billing.model.User;
import com.example.billing.repository.BillingRepository;
import com.example.billing.repository.PlanRepository;
import com.example.billing.service.DashboardService;
import com.example.billing.service.UserDetailsServiceImpl;

class DashboardControllerTests {
	@Test
	void returnsEveryActivePlanWithOnlyItsOwnBillSummary() throws Exception {
		var users = mock(UserDetailsServiceImpl.class);
		var plans = mock(PlanRepository.class);
		var bills = mock(BillingRepository.class);
		var mvc = MockMvcBuilders.standaloneSetup(new DashboardController(new DashboardService(users, plans, bills))).build();
		var account = new User(1L, "alice@example.test", "", "CUST-1", "Alice", true, 1, "ADMIN");
		var principal = UsernamePasswordAuthenticationToken.authenticated(account.email(), null,
				List.of(new SimpleGrantedAuthority("BILL_GRANT")));
		var planIds = List.of("A", "B", "C");
		var activePlans = planIds.stream().map(id -> new TelecomPlan(id, id, "INR",
				BigDecimal.TEN, 0, BigDecimal.ZERO, 0, BigDecimal.ZERO, BigDecimal.ZERO)).toList();
		var due = LocalDate.of(2026, 12, 2);
		when(users.getUserByEmail(account.email())).thenReturn(account);
		when(plans.findActivePlansByUserId(account.userId())).thenReturn(activePlans);
		when(bills.getLatestBillSummariesForPlans(account.userId(), planIds)).thenReturn(Map.of(
				"A", new DashboardBillSummary(BigDecimal.TEN, "INR", "PAID", due),
				"C", new DashboardBillSummary(BigDecimal.ONE, "INR", "UNPAID", due)));

		mvc.perform(get("/api/v1/me/dashboard").principal(principal))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.permissions[0]").value("BILL_GRANT"))
				.andExpect(jsonPath("$.plans.length()").value(3))
				.andExpect(jsonPath("$.plans[0].latestBill.paymentStatus").value("PAID"))
				.andExpect(jsonPath("$.plans[1].plan.planId").value("B"))
				.andExpect(jsonPath("$.plans[1].latestBill").isEmpty())
				.andExpect(jsonPath("$.plans[2].latestBill.totalAmount").value(1))
				.andExpect(jsonPath("$.plans[2].latestBill.dueDate").value("2026-12-02"));
	}
}
