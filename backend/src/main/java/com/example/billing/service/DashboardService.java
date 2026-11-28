package com.example.billing.service;

import java.util.Set;

import org.springframework.stereotype.Service;

import com.example.billing.dto.DashboardResponse;
import com.example.billing.dto.DashboardResponse.PlanCard;
import com.example.billing.model.TelecomPlan;
import com.example.billing.repository.BillingRepository;
import com.example.billing.repository.PlanRepository;

@Service
public class DashboardService {
	private final UserDetailsServiceImpl users;
	private final PlanRepository plans;
	private final BillingRepository bills;

	public DashboardService(UserDetailsServiceImpl users, PlanRepository plans, BillingRepository bills) {
		this.users = users;
		this.plans = plans;
		this.bills = bills;
	}

	public DashboardResponse getDashboard(String email, Set<String> permissions) {
		var userId = users.getUserByEmail(email).userId();
		var activePlans = plans.findActivePlansByUserId(userId);
		var latestBills = bills.getLatestBillSummariesForPlans(userId, activePlans.stream().map(TelecomPlan::planId).toList());
		var cards = activePlans.stream().map(plan -> new PlanCard(plan, latestBills.get(plan.planId()))).toList();
		return new DashboardResponse(permissions, cards);
	}
}
