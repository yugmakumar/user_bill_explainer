package com.example.billing.model;

import java.math.BigDecimal;

/** The plan terms in force when a bill was calculated, saved with the bill so it never depends on today's plan. */
public record PlanTerms(
		BigDecimal monthlyPlanFee,
		int includedDataGb,
		BigDecimal extraDataRatePerGb,
		int includedCallMinutes,
		BigDecimal extraCallRatePerMinute,
		BigDecimal roamingRatePerDay) {

	public static PlanTerms of(TelecomPlan plan) {
		return new PlanTerms(plan.monthlyPlanFee(), plan.includedDataGb(), plan.extraDataRatePerGb(),
				plan.includedCallMinutes(), plan.extraCallRatePerMinute(), plan.roamingRatePerDay());
	}
}
