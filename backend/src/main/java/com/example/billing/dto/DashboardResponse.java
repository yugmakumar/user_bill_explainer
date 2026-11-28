package com.example.billing.dto;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;

import com.example.billing.model.TelecomPlan;

public record DashboardResponse(Set<String> permissions, List<PlanCard> plans) {
	public record PlanCard(TelecomPlan plan, DashboardBillSummary latestBill) {}

	public record DashboardBillSummary(BigDecimal totalAmount, String currency, String paymentStatus, LocalDate dueDate) {}
}
