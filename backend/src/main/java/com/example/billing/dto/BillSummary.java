package com.example.billing.dto;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import com.example.billing.model.Bill;

public record BillSummary(List<Entry> bills, String nextBefore) {
	public record Entry(String billId, String billingMonth, LocalDate cycleStart, BigDecimal totalAmount, String currency,
			Bill.Breakdown breakdown) {}
}
