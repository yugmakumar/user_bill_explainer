package com.example.billing.repository;

import java.time.YearMonth;
import java.util.List;
import java.util.Optional;


import com.example.billing.model.Bill;
import com.example.billing.model.MonthlyUsage;

public interface BillingRepository {
	Optional<Bill> findBillById(String billId);

	Optional<Bill> findIssuedBill(String userId, YearMonth month);

	int MAX_LATEST_BILLS = 12;

	/**
	 * Returns the latest revision of the user's most recent issued months, newest first.
	 *
	 * @param before only months earlier than this one, or {@code null} for no limit
	 * @param n how many months to return, from 1 to {@link #MAX_LATEST_BILLS}
	 */
	List<Bill> findLatestBills(String userId, YearMonth before, int n);

	/** Saves this bill revision. The caller sets the revision number. */
	Bill appendRevision(Bill bill);

	Optional<MonthlyUsage> findUsageByUserIdAndMonth(String userId, YearMonth month);
}
