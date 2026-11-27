package com.example.billing.model;

import java.time.LocalDate;
import java.time.YearMonth;

public record BillingCycle(LocalDate start, LocalDate end) {
	// The billing month names the month containing the last day of the cycle.
	public static BillingCycle endingIn(YearMonth month, int startDay) {
		if (startDay < 1 || startDay > 31) {
			throw new IllegalArgumentException("Invalid user cycle start day");
		}
		YearMonth next = startDay == 1 ? month.plusMonths(1) : month;
		YearMonth first = next.minusMonths(1);
		return new BillingCycle(first.atDay(Math.min(startDay, first.lengthOfMonth())),
				next.atDay(Math.min(startDay, next.lengthOfMonth())).minusDays(1));
	}
}
