package com.example.billing.service;

import java.time.YearMonth;
import java.util.NoSuchElementException;
import java.util.Optional;

import org.springframework.web.server.ResponseStatusException;

import com.example.billing.dto.BillHistoryPage;
import com.example.billing.dto.LatestBills;
import com.example.billing.model.Bill;
import com.example.billing.model.TelecomPlan;

public interface BillingService {
	/**
	 * Issues a new bill revision for a closed billing cycle, then generates its explanation.
	 * The revision stays saved if explanation generation fails. A {@link ResponseStatusException}
	 * from that step sets the explanation status to {@code FAILED}. Other runtime errors propagate.
	 *
	 * @param email the signed-in user’s email
	 * @param month the month in which the billing cycle ends
	 * @return the bill ID, revision number, bill status, and explanation status
	 * @throws NoSuchElementException if the user or usage record is missing, or the cycle starts in the future
	 * @throws ResponseStatusException if the cycle is still open or the usage dates do not match the cycle
	 * @throws IllegalStateException if the plan referenced by the usage record is missing
	 */
	GenerationResult generateBill(String email, YearMonth month);

	/**
	 * Looks up the latest issued revision for a billing month. If the cycle is open and
	 * no bill has been issued, calculates an estimate from the recorded usage.
	 *
	 * @param email the signed-in user’s email
	 * @param month the month in which the billing cycle ends
	 * @return the issued bill with its current payment status and any saved explanation, or an estimate
	 * @throws NoSuchElementException if an estimate is needed and the user or usage record is missing,
	 *         or the cycle starts in the future
	 * @throws ResponseStatusException if a closed cycle is awaiting bill generation or the usage dates
	 *         for an estimate do not match the billing cycle
	 * @throws IllegalStateException if the plan needed for an estimate is missing
	 */
	Bill getBill(String email, YearMonth month);

	/**
	 * Retrieves the latest revision for each of the two most recent months with an issued bill.
	 * Each bill includes its current payment status and any saved explanation.
	 *
	 * @param email the signed-in user’s email
	 * @return the latest and previous bills. With one issued month, the previous bill is
	 *         {@code null}. With no issued bills, both are {@code null}.
	 */
	LatestBills getLatestBills(String email);

	/**
	 * Lists issued bill summaries from newest to oldest, using the latest revision for each month.
	 *
	 * @param email the signed-in user’s email
	 * @param before include only months earlier than this month, or use {@code null} for the first page
	 * @return up to four summaries and a {@code nextBefore} month for fetching the next page.
	 *         This month is {@code null} when the history is exhausted.
	 */
	BillHistoryPage getBillHistory(String email, YearMonth before);

	/**
	 * Looks up a telecom plan by its ID.
	 *
	 * @param planId the plan ID
	 * @return the matching plan, or an empty optional if the ID is unknown
	 */
	Optional<TelecomPlan> findPlan(String planId);

	record GenerationResult(String billId, int revision, String billStatus, String explanationStatus) {}
}