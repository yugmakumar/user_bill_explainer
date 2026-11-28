package com.example.billing.model;

import java.math.BigDecimal;

public record TelecomPlan(
		String planId,
		String service,
		String currency,
		BigDecimal monthlyPlanFee,
		int includedDataGb,
		BigDecimal extraDataRatePerGb,
		int includedCallMinutes,
		BigDecimal extraCallRatePerMinute,
		BigDecimal roamingRatePerDay) {
}
