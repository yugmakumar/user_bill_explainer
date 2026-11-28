package com.example.billing.repository;

import java.time.YearMonth;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import tools.jackson.databind.ObjectMapper;

import com.example.billing.model.Bill;
import com.example.billing.dto.BillSummary;
import com.example.billing.dto.DashboardResponse.DashboardBillSummary;
import com.example.billing.model.MonthlyUsage;
import com.example.billing.model.BillingCycle;

@Repository
public class BillingRepositoryImpl implements BillingRepository {
	private static final String PLAN_FILTER = """
			AND (CAST(:planId AS text) IS NULL OR
			     (bill_snapshot ->> 'planId' = :planId AND bill_snapshot ->> 'billStatus' = 'ISSUED'))
			""";
	private final ObjectMapper mapper;
	private final JdbcClient db;

	public BillingRepositoryImpl(ObjectMapper mapper, JdbcClient db) {
		this.mapper = mapper;
		this.db = db;
	}

	@Override
	public Optional<MonthlyUsage> findUsageByUserIdAndMonth(String userId, String planId, YearMonth month) {
		var startDay = db.sql("SELECT cycle_start_day FROM app_user WHERE user_id = ?")
				.param(userId).query(Integer.class).optional();
		if (startDay.isEmpty()) return Optional.empty();

		var cycle = BillingCycle.endingIn(month, startDay.get());
		return db.sql("""
				SELECT plan_id, SUM(data_used_gb) AS data_gb, SUM(call_minutes_used) AS call_minutes,
				       COUNT(*) FILTER (WHERE used_roaming) AS roaming_days
				FROM daily_usage
				WHERE user_id = ? AND usage_date BETWEEN ? AND ?
				  AND (CAST(? AS text) IS NULL OR plan_id = ?)
				GROUP BY plan_id
				""").params(userId, cycle.start(), cycle.end(), planId, planId)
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
	public Optional<Bill> findIssuedBill(String userId, YearMonth month, String planId) {
		return db.sql("""
				SELECT bill_snapshot FROM bills
				WHERE user_id = :userId AND billing_month = :month
				""" + PLAN_FILTER + """
				ORDER BY revision DESC
				LIMIT 1
				""").param("userId", userId).param("month", month.toString()).param("planId", planId, java.sql.Types.VARCHAR)
				.query((row, index) -> mapper.readValue(row.getString("bill_snapshot"), Bill.class))
				.optional();
	}

	@Override
	public List<Bill> getBillsNewestFirst(String userId, YearMonth before, int n, String planId, boolean includeNext) {
		if (n < 1 || n > MAX_LATEST_BILLS) {
			throw new IllegalArgumentException("n must be between 1 and " + MAX_LATEST_BILLS);
		}
		// DISTINCT ON keeps the first row of each month: its highest revision.
		return db.sql("""
				SELECT DISTINCT ON (billing_month) bill_snapshot FROM bills
				WHERE user_id = :userId AND billing_month < :before
				""" + PLAN_FILTER + """
				ORDER BY billing_month DESC, revision DESC
				LIMIT :limit
				""").param("userId", userId).param("before", before == null ? "9999-12" : before.toString())
				.param("planId", planId, java.sql.Types.VARCHAR).param("limit", includeNext ? n + 1 : n)
				.query((row, index) -> mapper.readValue(row.getString("bill_snapshot"), Bill.class))
				.list();
	}

	@Override
	public List<BillSummary.Entry> getBillSummariesNewestFirst(String userId, YearMonth before, int n,
			String planId, boolean includeNext) {
		if (n < 1 || n > MAX_LATEST_BILLS) {
			throw new IllegalArgumentException("n must be between 1 and " + MAX_LATEST_BILLS);
		}
		// Same selection as getBillsNewestFirst; only the summary fields leave the database.
		return db.sql("""
				SELECT DISTINCT ON (billing_month) bill_id, billing_month,
				       (bill_snapshot ->> 'cycleStart')::date AS cycle_start,
				       (bill_snapshot ->> 'totalAmount')::numeric AS total_amount,
				       bill_snapshot ->> 'currency' AS currency,
				       bill_snapshot -> 'breakdown' AS breakdown
				FROM bills
				WHERE user_id = :userId AND billing_month < :before
				""" + PLAN_FILTER + """
				ORDER BY billing_month DESC, revision DESC
				LIMIT :limit
				""").param("userId", userId).param("before", before == null ? "9999-12" : before.toString())
				.param("planId", planId, java.sql.Types.VARCHAR).param("limit", includeNext ? n + 1 : n)
				.query((row, index) -> {
					var breakdown = row.getString("breakdown");
					return new BillSummary.Entry(row.getString("bill_id"), row.getString("billing_month"),
							row.getObject("cycle_start", LocalDate.class), row.getBigDecimal("total_amount"), row.getString("currency"),
							breakdown == null ? null : mapper.readValue(breakdown, Bill.Breakdown.class));
				})
				.list();
	}

	@Override
	public Map<String, DashboardBillSummary> getLatestBillSummariesForPlans(String userId, List<String> planIds) {
		if (planIds.isEmpty()) return Map.of();
		return db.sql("""
				WITH latest AS (
				    SELECT DISTINCT ON (bill_snapshot ->> 'planId') bill_snapshot ->> 'planId' AS plan_id,
				           bill_id, bill_snapshot
				    FROM bills
				    WHERE user_id = :userId AND bill_snapshot ->> 'planId' IN (:planIds)
				      AND bill_snapshot ->> 'billStatus' = 'ISSUED'
				    ORDER BY bill_snapshot ->> 'planId', billing_month DESC, revision DESC
				)
				SELECT plan_id, (bill_snapshot ->> 'totalAmount')::numeric AS amount,
				       bill_snapshot ->> 'currency' AS currency, (bill_snapshot ->> 'issuedAt')::date AS issued_at,
				       CASE WHEN EXISTS (SELECT 1 FROM payments p WHERE p.bill_id = latest.bill_id AND p.status = 'succeeded')
				            THEN 'PAID' ELSE bill_snapshot ->> 'paymentStatus' END AS payment_status
				FROM latest
				""").param("userId", userId).param("planIds", planIds).query(rows -> {
			var summaries = new HashMap<String, DashboardBillSummary>();
			while (rows.next()) {
				var issued = rows.getObject("issued_at", LocalDate.class);
				summaries.put(rows.getString("plan_id"), new DashboardBillSummary(rows.getBigDecimal("amount"),
						rows.getString("currency"), rows.getString("payment_status"), issued == null ? null : issued.plusDays(15)));
			}
			return summaries;
		});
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
