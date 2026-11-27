package com.example.billing.repository;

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
				SELECT plan_id, currency, monthly_plan_fee, included_data_gb, extra_data_rate_per_gb,
				       included_call_minutes, extra_call_rate_per_minute, roaming_rate_per_day
				FROM plans WHERE plan_id = ?
				""").param(planId).query(TelecomPlan.class).optional();
	}
}
