package com.example.billing.repository;

import java.time.YearMonth;
import java.util.List;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import tools.jackson.databind.ObjectMapper;

import com.example.billing.model.Bill;
import com.example.billing.model.MonthlyUsage;
import com.example.billing.model.BillingCycle;

@Repository
public class BillingRepositoryImpl implements BillingRepository {
	private final ObjectMapper mapper;
	private final JdbcClient db;

	public BillingRepositoryImpl(ObjectMapper mapper, JdbcClient db) {
		this.mapper = mapper;
		this.db = db;
	}

	@Override
	public Optional<MonthlyUsage> findUsageByUserIdAndMonth(String userId, YearMonth month) {
		var startDay = db.sql("SELECT cycle_start_day FROM app_user WHERE user_id = ?")
				.param(userId).query(Integer.class).optional();
		if (startDay.isEmpty()) return Optional.empty();

		var cycle = BillingCycle.endingIn(month, startDay.get());
		return db.sql("""
				SELECT plan_id, SUM(data_used_gb) AS data_gb, SUM(call_minutes_used) AS call_minutes,
				       COUNT(*) FILTER (WHERE used_roaming) AS roaming_days
				FROM daily_usage
				WHERE user_id = ? AND usage_date BETWEEN ? AND ?
				GROUP BY plan_id
				""").params(userId, cycle.start(), cycle.end())
				.query((row, index) -> new MonthlyUsage(userId, row.getString("plan_id"), month,
						row.getBigDecimal("data_gb"), row.getInt("call_minutes"), row.getInt("roaming_days"),
						cycle.start(), cycle.end()))
				.optional();
	}

	@Override
	public Optional<Bill> findBillById(String billId) {
		return db.sql("SELECT bill_snapshot FROM bills WHERE bill_id = ?")
				.param(billId)
				.query((row, index) -> mapper.readValue(row.getString("bill_snapshot"), Bill.class))
				.optional();
	}

	@Override
	public Optional<Bill> findIssuedBill(String userId, YearMonth month) {
		return db.sql("""
				SELECT bill_snapshot FROM bills
				WHERE user_id = ? AND billing_month = ?
				ORDER BY revision DESC
				LIMIT 1
				""").params(userId, month.toString())
				.query((row, index) -> mapper.readValue(row.getString("bill_snapshot"), Bill.class))
				.optional();
	}

	@Override
	public List<Bill> findLatestBills(String userId, YearMonth before, int n) {
		if (n < 1 || n > MAX_LATEST_BILLS) {
			throw new IllegalArgumentException("n must be between 1 and " + MAX_LATEST_BILLS);
		}
		// DISTINCT ON keeps the first row of each month: its highest revision.
		return db.sql("""
				SELECT DISTINCT ON (billing_month) bill_snapshot FROM bills
				WHERE user_id = ? AND billing_month < ?
				ORDER BY billing_month DESC, revision DESC
				LIMIT ?
				""").params(userId, before == null ? "9999-12" : before.toString(), n)
				.query((row, index) -> mapper.readValue(row.getString("bill_snapshot"), Bill.class))
				.list();
	}

	@Override
	@Transactional
	public Bill appendRevision(Bill bill) {
		db.sql("INSERT INTO bills (bill_snapshot) VALUES (?::jsonb)")
				.param(mapper.writeValueAsString(bill))
				.update();
		return bill;
	}
}
