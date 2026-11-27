package com.example.billing.model;

import java.math.BigDecimal;

/** The usage a bill was calculated from, saved with the bill so it never depends on the usage feed. */
public record BillUsage(BigDecimal dataUsedGb, int callMinutesUsed, int roamingDays) {

	public static BillUsage of(MonthlyUsage usage) {
		return new BillUsage(usage.dataUsedGb(), usage.callMinutesUsed(), usage.roamingDays());
	}
}
