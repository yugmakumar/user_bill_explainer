package com.example.billing.repository;

import java.time.YearMonth;
import java.util.List;
import java.util.Map;
import java.util.Optional;


import com.example.billing.model.Bill;
import com.example.billing.dto.BillSummary;
import com.example.billing.dto.DashboardResponse.DashboardBillSummary;
import com.example.billing.model.MonthlyUsage;

public interface BillingRepository {
	Optional<Bill> findBillById(String billId);

	default Optional<Bill> findIssuedBill(String userId, YearMonth month) {
		return findIssuedBill(userId, month, null);
	}

	Optional<Bill> findIssuedBill(String userId, YearMonth month, String planId);

	int MAX_LATEST_BILLS = 12;

	/**
	 * Returns the latest revision of the user's most recent issued months, newest first.
	 *
	 * @param before only months earlier than this one, or {@code null} for no limit
	 * @param n how many months to return, from 1 to {@link #MAX_LATEST_BILLS}
	 * @param includeNext fetch one extra bill if available to detect a following page
	 */
	List<Bill> getBillsNewestFirst(String userId, YearMonth before, int n, String planId, boolean includeNext);

	/**
	 * Same selection and order as {@link #getBillsNewestFirst}, but reads only the summary fields
	 * from the database instead of whole bills.
	 */
	List<BillSummary.Entry> getBillSummariesNewestFirst(String userId, YearMonth before, int n,
			String planId, boolean includeNext);

	/** Returns the latest issued bill summary for each requested plan that has one. */
	Map<String, DashboardBillSummary> getLatestBillSummariesForPlans(String userId, List<String> planIds);

	/** Saves this bill revision. The caller sets the revision number. */
	Bill appendRevision(Bill bill);

	/** Usage for one plan in the user's billing cycle; with a null plan, the user's only plan. */
	Optional<MonthlyUsage> findUsageByUserIdAndMonth(String userId, String planId, YearMonth month);
}
