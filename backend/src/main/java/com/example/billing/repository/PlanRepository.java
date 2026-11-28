package com.example.billing.repository;

import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import com.example.billing.model.TelecomPlan;

@Repository
public class PlanRepository {
	private final JdbcClient db;

	public PlanRepository(JdbcClient db) {
		this.db = db;
	}

	public Optional<TelecomPlan> findPlanById(String planId) {
		return db.sql("""
				SELECT plan_id, service, currency, monthly_plan_fee, included_data_gb, extra_data_rate_per_gb,
				       included_call_minutes, extra_call_rate_per_minute, roaming_rate_per_day
				FROM plans WHERE plan_id = ?
				""").param(planId).query(TelecomPlan.class).optional();
	}

	public List<TelecomPlan> findActivePlansByUserId(String userId) {
		return db.sql("""
				SELECT p.plan_id, p.service, p.currency, p.monthly_plan_fee, p.included_data_gb,
				       p.extra_data_rate_per_gb, p.included_call_minutes, p.extra_call_rate_per_minute,
				       p.roaming_rate_per_day
				FROM user_plan up
				JOIN plans p ON p.plan_id = up.plan_id
				WHERE up.user_id = ? AND up.is_active AND up.effective_from <= CURRENT_TIMESTAMP
				ORDER BY p.service, p.plan_id
				""").param(userId).query(TelecomPlan.class).list();
	}
}
