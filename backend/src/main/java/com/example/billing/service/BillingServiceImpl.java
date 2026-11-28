package com.example.billing.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.Optional;
import java.util.NoSuchElementException;
import java.util.concurrent.TimeUnit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import com.example.billing.dto.BillSummary;
import com.example.billing.model.Bill;
import com.example.billing.model.BillUsage;
import com.example.billing.model.PlanTerms;
import com.example.billing.model.BillingCycle;
import com.example.billing.model.TelecomPlan;
import com.example.billing.model.MonthlyUsage;
import com.example.billing.repository.PlanRepository;
import com.example.billing.repository.PaymentRepository;
import com.example.billing.model.User;
import com.example.billing.repository.BillingRepository;
import com.example.billing.repository.BillExplanationRepository;

@Service
public class BillingServiceImpl implements BillingService {
	private static final Logger log = LoggerFactory.getLogger(BillingServiceImpl.class);

	private final BillingRepository repository;
	private final PlanRepository plans;
	private final Clock clock;
	private final PaymentRepository payments;
	private final BillExplanationRepository explanations;
	private final ExplanationService explanationService;
	private final UserDetailsServiceImpl users;

	public BillingServiceImpl(BillingRepository repository, PlanRepository plans, Clock clock, BillExplanationRepository explanations,
			ExplanationService explanationService, PaymentRepository payments, UserDetailsServiceImpl users) {
		this.payments = payments;
		this.repository = repository;
		this.plans = plans;
		this.clock = clock;
		this.explanations = explanations;
		this.explanationService = explanationService;
		this.users = users;
	}

	@Override
	public GenerationResult generateBill(String operatorEmail, String userId, String planId, YearMonth month) {
		// The operator must be an enabled user; the result is not needed.
		users.getUserByEmail(operatorEmail);
		// The bill is for this user, who must still be active and own the chosen plan.
		var account = users.getActiveUserById(userId);
		if (plans.findActivePlansByUserId(userId).stream().noneMatch(plan -> plan.planId().equals(planId))) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Select one of the user's active plans.");
		}
		long started = System.nanoTime();
		log.info("Bill generation started: month={}", month);
		Bill bill;
		try {
			// Each generation saves a new revision; the first bill for a month is revision 1.
			int revision = repository.findIssuedBill(account.userId(), month, planId).map(Bill::revision).orElse(0) + 1;
			bill = repository.appendRevision(calculateIssuedBill(account, planId, month, revision));
		} catch (ResponseStatusException ex) {
			// For example, the billing cycle is still open.
			log.warn("Bill generation rejected: month={} status={} reason={}", month, ex.getStatusCode().value(), ex.getReason());
			throw ex;
		} catch (NoSuchElementException ex) {
			log.warn("Bill generation rejected: month={} status=404 reason=no billable usage", month);
			throw ex;
		} catch (RuntimeException ex) {
			log.error("Bill generation failed during calculation or storage: month={}", month, ex);
			throw ex;
		}
		log.info("Bill revision saved: billId={} revision={}", bill.billId(), bill.revision());
		// The bill is already saved. A failed explanation does not undo it: the caller gets
		// FAILED and can retry by generating the bill again.
		String explanationStatus;
		try {
			explanationService.explain(bill);
			explanationStatus = "SUCCESS";
		} catch (ResponseStatusException ex) {
			explanationStatus = "FAILED";
			log.warn("Issued bill explanation failed: billId={} revision={} status={} reason={}",
					bill.billId(), bill.revision(), ex.getStatusCode().value(), ex.getReason());
		} catch (RuntimeException ex) {
			log.error("Unexpected explanation failure after bill was saved: billId={} revision={}", bill.billId(), bill.revision(), ex);
			throw ex;
		}
		log.info("Bill generation completed: billId={} revision={} billStatus={} explanationStatus={} durationMs={}",
				bill.billId(), bill.revision(), bill.billStatus(), explanationStatus, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started));
		return new GenerationResult(bill.billId(), bill.revision(), bill.billStatus(), explanationStatus);
	}

	@Override
	public Bill getBill(String email, YearMonth month, String planId) {
		var account = users.getUserByEmail(email);
		if (planId != null) {
			return repository.findIssuedBill(account.userId(), month, planId).map(this::withBillDetails)
					.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "No issued bill for this plan and month."));
		}
		return repository.findIssuedBill(account.userId(), month)
				.map(this::withBillDetails)
				.orElseGet(() -> previewBill(account, null, month));
	}

	private Bill withBillDetails(Bill bill) {
		var current = payments.isPaid(bill.billId()) ? bill.asPaid() : bill;
		return current.withExplanation(explanations.latestSuccessfulExplanation(bill.billId()).orElse(null));
	}

	@Override
	public Optional<Bill> getLatestBill(String email, String planId) {
		var account = users.getUserByEmail(email);
		return repository.getBillsNewestFirst(account.userId(), null, 1, planId, false).stream()
				.findFirst().map(this::withBillDetails);				
	}

	@Override
	public BillSummary getBillSummaryHistory(String email, YearMonth before, String planId, int count) {
		if (count < 1 || count > BillingRepository.MAX_LATEST_BILLS) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "count must be between 1 and " + BillingRepository.MAX_LATEST_BILLS);
		}
		var account = users.getUserByEmail(email);
		var page = repository.getBillSummariesNewestFirst(account.userId(), before, count, planId, true);
		var entries = page.stream().limit(count).toList();
		String nextBefore = page.size() > count ? page.get(count - 1).billingMonth() : null;
		return new BillSummary(entries, nextBefore);
	}

	private record BillingPeriod(BillingCycle cycle, MonthlyUsage usage, LocalDate today) {}

	private BillingPeriod loadBillingPeriod(User account, String planId, YearMonth month) {
		var cycle = BillingCycle.endingIn(month, account.cycleStartDay());
		var usage = repository.findUsageByUserIdAndMonth(account.userId(), planId, month).orElseThrow(NoSuchElementException::new);
		var today = LocalDate.now(clock);
		if (today.isBefore(cycle.start())) throw new NoSuchElementException();
		return new BillingPeriod(cycle, usage, today);
	}

	private Bill calculateIssuedBill(User account, String planId, YearMonth month, int revision) {
		var period = loadBillingPeriod(account, planId, month);
		if (!period.today().isAfter(period.cycle().end())) {
			throw new ResponseStatusException(HttpStatus.CONFLICT, "Billing cycle is still open");
		}
		return calculateBill(period, period.today(), revision);
	}

	private Bill previewBill(User account, String planId, YearMonth month) {
		var period = loadBillingPeriod(account, planId, month);
		if (period.today().isAfter(period.cycle().end())) {
			var pending = new ResponseStatusException(HttpStatus.CONFLICT, "Bill pending generation");
			pending.getBody().setProperty("code", "BILL_NOT_ISSUED");
			throw pending;
		}
		return calculateBill(period, null, null);
	}

	@Override
	public Optional<TelecomPlan> findPlan(String planId) {
		return plans.findPlanById(planId);
	}

	@Override
	public List<TelecomPlan> getActivePlansByUserId(String userId) {
		return plans.findActivePlansByUserId(userId);
	}

	private Bill calculateBill(BillingPeriod period, LocalDate issuedAt, Integer revision) {
		var usage = period.usage();
		var cycle = period.cycle();
		if (!cycle.start().equals(usage.cycleStart()) || !cycle.end().equals(usage.cycleEnd())) {
			throw new ResponseStatusException(HttpStatus.CONFLICT, "Usage dates do not match the user's cycle");
		}
		var plan = plans.findPlanById(usage.planId())
				.orElseThrow(() -> new IllegalStateException("Missing plan " + usage.planId()));

		// Copy the plan terms and usage first, then calculate only from those copies, so the saved
		// bill always explains its own charges.
		var terms = PlanTerms.of(plan);
		var billUsage = BillUsage.of(usage);
		var extraDataGb = billUsage.dataUsedGb().subtract(BigDecimal.valueOf(terms.includedDataGb())).max(BigDecimal.ZERO);
		int extraMinutes = Math.max(0, billUsage.callMinutesUsed() - terms.includedCallMinutes());
		var extraData = new Bill.UsageCharge(extraDataGb, terms.extraDataRatePerGb());
		var extraCalls = new Bill.UsageCharge(BigDecimal.valueOf(extraMinutes), terms.extraCallRatePerMinute());
		var roaming = new Bill.UsageCharge(BigDecimal.valueOf(billUsage.roamingDays()), terms.roamingRatePerDay());
		var extraDataCharge = chargeAmount(extraData);
		var extraCallCharge = chargeAmount(extraCalls);
		var roamingCharge = chargeAmount(roaming);
		var subtotal = terms.monthlyPlanFee().add(extraDataCharge).add(extraCallCharge).add(roamingCharge);
		var cgst = taxCharge(subtotal, CGST_RATE);
		var sgst = taxCharge(subtotal, SGST_RATE);
		var totalTax = cgst.amount().add(sgst.amount());
		var breakdown = new Bill.Breakdown(terms.monthlyPlanFee(), extraDataCharge, extraCallCharge,
				roamingCharge, extraData, extraCalls, roaming, subtotal, cgst, sgst, totalTax);
		var total = subtotal.add(totalTax);

		String userNumber = usage.userId().replaceFirst("^CUST-", "");
		String billId = "BILL-" + usage.billingMonth() + "-" + userNumber + "-" + plan.planId();
		if (revision != null && revision > 1) billId += "-R" + revision;
		var bill = new Bill(billId, usage.userId(), plan.planId(), usage.billingMonth().toString(),
				plan.currency(), total, issuedAt == null ? null : "UNPAID", breakdown, cycle.start(), cycle.end(),
				issuedAt, issuedAt == null ? "ESTIMATE" : "ISSUED", terms, billUsage, null, revision);
		log.info("Calculated bill for billing month {}", usage.billingMonth());
		return bill;
	}

	private static BigDecimal chargeAmount(Bill.UsageCharge charge) {
		return charge.quantity().multiply(charge.unitRate());
	}

	// GST on telecom services: 18%, split equally between central and state tax.
	private static final BigDecimal CGST_RATE = new BigDecimal("0.09");
	private static final BigDecimal SGST_RATE = new BigDecimal("0.09");

	private static Bill.TaxCharge taxCharge(BigDecimal subtotal, BigDecimal rate) {
		return new Bill.TaxCharge(rate, subtotal.multiply(rate).setScale(2, RoundingMode.HALF_UP));
	}
}
