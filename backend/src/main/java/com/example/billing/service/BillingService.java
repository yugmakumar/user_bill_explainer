package com.example.billing.service;

import java.time.YearMonth;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Optional;

import org.springframework.web.server.ResponseStatusException;

import com.example.billing.dto.BillSummary;
import com.example.billing.dto.LatestBills;
import com.example.billing.model.Bill;
import com.example.billing.model.TelecomPlan;

public interface BillingService {
	/**
	 * Issues a new bill revision for a closed billing cycle, then generates its explanation.
	 * The revision stays saved if explanation generation fails. A {@link ResponseStatusException}
	 * from that step sets the explanation status to {@code FAILED}. Other runtime errors propagate.
	 *
	 * @param operatorEmail the signed-in operator’s email
	 * @param userId the selected active user's billing ID
	 * @param planId one of the user's active plans; the bill covers only this plan's usage
	 * @param month the month in which the billing cycle ends
	 * @return the bill ID, revision number, bill status, and explanation status
	 * @throws NoSuchElementException if the usage record is missing or the cycle starts in the future
	 * @throws ResponseStatusException if either account is unavailable, the plan is not active for the user,
	 *         the cycle is still open,
	 *         or the usage dates do not match the cycle
	 * @throws IllegalStateException if the plan referenced by the usage record is missing
	 */
	GenerationResult generateBill(String operatorEmail, String userId, String planId, YearMonth month);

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
	default Bill getBill(String email, YearMonth month) {
		return getBill(email, month, null);
	}

	/** With a plan ID, only returns an issued bill for that plan and month. */
	Bill getBill(String email, YearMonth month, String planId);

	/**
	 * Retrieves the latest revision for each of the two most recent months with an issued bill.
	 * Each bill includes its current payment status and any saved explanation.
	 *
	 * @param email the signed-in user’s email
	 * @param planId limits results to this plan, or all plans when null
	 * @return the latest and previous bills. With one issued month, the previous bill is
	 *         {@code null}. With no issued bills, both are {@code null}.
	 */
	LatestBills getLatestBills(String email, String planId);

	/**
	 * Lists issued bill summaries from newest to oldest, using the latest revision for each month.
	 *
	 * @param email the signed-in user’s email
	 * @param before include only months earlier than this month, or use {@code null} for the first page
	 * @param planId limits results to this plan, or all plans when null
	 * @param count number of bills requested, from 1 to 12
	 * @return up to {@code count} summaries and a {@code nextBefore} month for fetching the next page.
	 *         This month is {@code null} when the history is exhausted.
	 */
	BillSummary getBillHistory(String email, YearMonth before, String planId, int count);

	/**
	 * Looks up a telecom plan by its ID.
	 *
	 * @param planId the plan ID
	 * @return the matching plan, or an empty optional if the ID is unknown
	 */
	Optional<TelecomPlan> findPlan(String planId);

	/** Returns all currently active plans for the user, or an empty list if none are active. */
	List<TelecomPlan> getActivePlansByUserId(String userId);

	record GenerationResult(String billId, int revision, String billStatus, String explanationStatus) {}
}
