package com.example.billing.model;

import com.fasterxml.jackson.annotation.JsonAlias;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.regex.Pattern;

public record Bill(
		String billId, @JsonAlias("customerId") String userId, String planId, String billingMonth,
		String currency, BigDecimal totalAmount, String paymentStatus, Breakdown breakdown,
		LocalDate cycleStart, LocalDate cycleEnd, LocalDate issuedAt, String billStatus,
		PlanTerms planTerms, BillUsage usage, String explanation, Integer revision) {

	private static final DateTimeFormatter MONTH_LABEL = DateTimeFormatter.ofPattern("MMM uuuu", Locale.ENGLISH);

	public String billingMonthLabel() {
		return YearMonth.parse(billingMonth).format(MONTH_LABEL);
	}

	public Bill asPaid() {
		return new Bill(billId, userId, planId, billingMonth, currency, totalAmount, "PAID",
				breakdown, cycleStart, cycleEnd, issuedAt, billStatus, planTerms, usage, explanation, revision);
	}

	public record Breakdown(BigDecimal planFee, BigDecimal extraDataCharge,
			BigDecimal extraCallCharge, BigDecimal roamingCharge,
			UsageCharge extraData, UsageCharge extraCalls, UsageCharge roaming,
			BigDecimal subtotal, TaxCharge cgst, TaxCharge sgst, BigDecimal totalTax) {
	}

	/** A tax applied to the bill subtotal: the rate as a fraction (0.09 for 9%) and the rounded amount. */
	public record TaxCharge(BigDecimal rate, BigDecimal amount) {
	}

	public Bill withExplanation(String text) {
		if (text != null && text.contains(billingMonth)) {
			// Older explanations can contain the ISO billing month. Preserve complete dates.
			text = text.replaceAll("\\b" + Pattern.quote(billingMonth) + "\\b(?!-\\d)", billingMonthLabel());
		}
		return new Bill(billId, userId, planId, billingMonth, currency, totalAmount, paymentStatus,
				breakdown, cycleStart, cycleEnd, issuedAt, billStatus, planTerms, usage, text, revision);
	}

	public record UsageCharge(BigDecimal quantity, BigDecimal unitRate) {
	}
}
