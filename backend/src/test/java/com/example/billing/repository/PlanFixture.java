package com.example.billing.repository;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import com.example.billing.model.TelecomPlan;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

public class PlanFixture {
	public static void stubPlan(PlanRepository plans) {
		var plan = new TelecomPlan("PLAN-499", "postpaid", "INR", BigDecimal.valueOf(499), 12,
				BigDecimal.valueOf(50), 100, BigDecimal.valueOf(2), BigDecimal.valueOf(100));
		when(plans.findPlanById(plan.planId())).thenReturn(Optional.of(plan));
		when(plans.findActivePlansByUserId(anyString())).thenReturn(List.of(plan));
	}
}
