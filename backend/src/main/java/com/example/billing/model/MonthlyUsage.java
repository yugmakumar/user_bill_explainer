package com.example.billing.model;

import com.fasterxml.jackson.annotation.JsonAlias;

import java.math.BigDecimal;
import java.time.YearMonth;
import java.time.LocalDate;

public record MonthlyUsage(
		@JsonAlias("customerId") String userId,
		String planId,
		YearMonth billingMonth,
		BigDecimal dataUsedGb,
		int callMinutesUsed,
		int roamingDays,
		LocalDate cycleStart,
		LocalDate cycleEnd) {
}
