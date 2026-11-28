package com.example.billing.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.Duration;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import com.example.billing.model.Bill;
import com.example.billing.repository.BillExplanationRepository;
import com.example.billing.repository.BillingRepository;
import com.example.billing.repository.BillExplanationRepository.Attempt;
import com.openai.client.OpenAIClient;
import com.openai.client.okhttp.OpenAIOkHttpClient;
import com.openai.errors.OpenAIException;
import com.openai.errors.OpenAIServiceException;
import com.openai.models.chat.completions.ChatCompletion;
import com.openai.models.chat.completions.ChatCompletionCreateParams;
import com.openai.models.moderations.ModerationCreateParams;
import com.openai.models.moderations.ModerationModel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
public class ExplanationServiceImpl implements ExplanationService {
	private static final Logger log = LoggerFactory.getLogger(ExplanationServiceImpl.class);

	private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("d MMM uuuu", Locale.ENGLISH);

	private final OpenAIClient client;
	private final String model;
	private final BillExplanationRepository history;
	private final BillingRepository bills;

	@Autowired
	public ExplanationServiceImpl(@Value("${OPENAI_API_KEY:}") String apiKey,
			@Value("${billing.explanation.model}") String model,
			@Value("${billing.explanation.timeout}") Duration timeout, BillExplanationRepository history,
			BillingRepository bills) {
		this(apiKey.isBlank() ? null : OpenAIOkHttpClient.builder()
				.apiKey(apiKey.strip()).timeout(timeout).maxRetries(0).build(), model, history, bills);
	}

	ExplanationServiceImpl(OpenAIClient client, String model, BillExplanationRepository history, BillingRepository bills) {
		this.client = client;
		this.model = model;
		this.history = history;
		this.bills = bills;
	}

	@Override
	public void explain(Bill bill) {
		// Give this explanation attempt its own ID so moderation can update the correct row.
		var id = UUID.randomUUID();
		var startedAt = Instant.now();
		long start = System.nanoTime();
		log.info("Bill explanation started: generationId={} billId={} model={} promptVersion={}",
				id, bill.billId(), model, ExplanationPrompt.VERSION);

		var draft = draft(bill, id);
		var attempt = draft.toAttempt(id, bill.billId(), startedAt);
		String errorCode = draft.errorCode();
		try {
			history.append(attempt);
			if (errorCode == null) {
				log.info("Bill explanation pending moderation: generationId={}", id);
				errorCode = moderate(attempt);
				history.finishModeration(attempt.afterModeration("omni-moderation-latest", errorCode));
			}
		} catch (RuntimeException ex) {
			log.error("Cannot save bill explanation attempt: generationId={} generationStatus={} errorCode={}",
					id, attempt.status(), errorCode, ex);
			throw unavailable();
		}
		long durationMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
		if (errorCode != null) {
			log.error("Bill explanation failed: generationId={} model={} errorCode={} durationMs={}", id, model, errorCode, durationMs);
			if ("MODERATION_FLAGGED".equals(errorCode) || "PII_DETECTED".equals(errorCode)) {
				throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT, "The generated explanation was flagged.");
			}
			throw unavailable();
		}
		log.info("Bill explanation completed: generationId={} model={} durationMs={}", id, attempt.model(), durationMs);
	}

	/** A generated explanation that passed the checks, or the error code of the first step that failed. */
	private record Draft(String model, String text, String errorCode, String piiStatus) {
		static Draft failed(String model, String errorCode, String piiStatus) {
			return new Draft(model, null, errorCode, piiStatus);
		}

		/** A failed draft is finished now; one that passed finishes after moderation. */
		Attempt toAttempt(UUID id, String billId, Instant startedAt) {
			boolean failed = errorCode != null;
			String piiVersion = "NOT_CHECKED".equals(piiStatus) ? null : PiiChecker.VERSION;
			return new Attempt(id, billId, ExplanationPrompt.VERSION, model, startedAt, failed ? Instant.now() : null,
					failed ? "FAILED" : "PENDING_MODERATION", text, errorCode, null, piiStatus, piiVersion);
		}
	}

	/**
	 * Generates the explanation, then checks it for personal details and for numbers that are not
	 * in the bill's facts. Stops at the first step that fails.
	 *
	 * @param bill the bill to explain
	 * @param id the explanation attempt ID, for logging
	 * @return the explanation, or the error code and PII status of the step that failed
	 */
	private Draft draft(Bill bill, UUID id) {
		if (client == null) return Draft.failed(model, "MISSING_API_KEY", "NOT_CHECKED");

		String facts;
		String text;
		String usedModel;
		try {
			// Kept so the reply's numbers can be checked against exactly what the model was given.
			facts = facts(bill, findPreviousBill(bill, id));
			var response = generate(facts);
			text = response.choices().stream()
					.filter(choice -> ChatCompletion.Choice.FinishReason.STOP.equals(choice.finishReason()))
					.flatMap(choice -> choice.message().content().stream())
					.filter(value -> !value.isBlank()).findFirst().orElse(null);
			usedModel = response.model();
		} catch (RuntimeException ex) {
			log.error("Bill explanation exception: generationId={} exception={} httpStatus={}", id,
					ex.getClass().getSimpleName(), ex instanceof OpenAIServiceException error ? error.statusCode() : "none");
			return Draft.failed(model, ex instanceof OpenAIException ? "PROVIDER_ERROR" : "GENERATION_ERROR", "NOT_CHECKED");
		}
		if (text == null) return Draft.failed(model, "EMPTY_RESPONSE", "NOT_CHECKED");

		Optional<PiiChecker.Category> detected;
		try {
			detected = PiiChecker.detect(text);
		} catch (RuntimeException ex) {
			log.error("Bill PII check failed: generationId={} exception={}", id, ex.getClass().getSimpleName());
			return Draft.failed(usedModel, "PII_CHECK_UNAVAILABLE", "UNAVAILABLE");
		}
		if (detected.isPresent()) {
			log.warn("Bill explanation blocked: generationId={} category={}", id, detected.get());
			return Draft.failed(usedModel, "PII_DETECTED", "DETECTED");
		}

		// Every number in the reply must appear in this bill's facts. Runs after the PII check, so a reply
		// that contains personal details (often numbers) is still recorded as PII_DETECTED.
		// A mismatch returns 503 like other failures: generating the bill again will usually succeed.
		var unsupported = NumberChecker.findUnsupported(text, facts);
		if (unsupported.isPresent()) {
			// A bill amount or usage figure is not personal data, and seeing it helps tune the prompt.
			log.warn("Bill explanation blocked: generationId={} unsupportedNumber={}", id, unsupported.get());
			return Draft.failed(usedModel, "NUMBER_MISMATCH", "CLEAR");
		}
		return new Draft(usedModel, text, null, "CLEAR");
	}

	/**
	 * Checks the generated explanation with the moderation provider.
	 *
	 * @param attempt the attempt containing the text to check
	 * @return {@code null} if the text passes, or the moderation error code
	 */
	private String moderate(Attempt attempt) {
		try {
			var request = ModerationCreateParams.builder().model(ModerationModel.OMNI_MODERATION_LATEST)
					.input(attempt.explanation()).build();
			var results = client.moderations().create(request).results();
			if (results.size() != 1) return "MODERATION_UNAVAILABLE";
			return results.getFirst().flagged() ? "MODERATION_FLAGGED" : null;
		} catch (RuntimeException ex) {
			log.error("Bill moderation exception: generationId={} exception={}", attempt.attemptId(), ex.getClass().getSimpleName());
			return "MODERATION_UNAVAILABLE";
		}
	}

	/**
	 * Finds last month's issued bill for the same user and plan, so the explanation can compare
	 * the two months. Uses the latest revision of that bill.
	 * The comparison is optional: if there is no such bill, or the lookup fails, the explanation
	 * is still generated without it.
	 *
	 * @param bill the bill being explained
	 * @param id the explanation attempt ID, for logging
	 * @return last month's bill, or empty if there is none or it cannot be read
	 */
	private Optional<Bill> findPreviousBill(Bill bill, UUID id) {
		var previousMonth = YearMonth.parse(bill.billingMonth()).minusMonths(1);
		try {
			var previous = bills.findIssuedBill(bill.userId(), previousMonth, bill.planId());
			if (previous.isPresent()) {
				log.info("Previous bill found for comparison: generationId={} previousBillId={} previousMonth={}",
						id, previous.get().billId(), previousMonth);
			} else {
				log.info("No previous bill for comparison: generationId={} previousMonth={}", id, previousMonth);
			}
			return previous;
		} catch (RuntimeException ex) {
			log.warn("Previous bill lookup failed, explaining without comparison: generationId={} previousMonth={} exception={}",
					id, previousMonth, ex.getClass().getSimpleName());
			return Optional.empty();
		}
	}

	/**
	 * Builds the facts about the bill that the model explains: month, cycle, total with GST, plan fee,
	 * usage against each allowance with the extra charges, and last month's total and changes.
	 * Each fact is one line. Leaves out calls and roaming when the plan has no allowance or rate for
	 * them (for example a WiFi plan), and roaming when there were no roaming days, so the model
	 * cannot mention them.
	 *
	 * @param bill the bill supplying the facts
	 * @param previous last month's bill for the same plan, if any
	 * @return the facts, one per line
	 */
	private static String facts(Bill bill, Optional<Bill> previous) {
		var charges = bill.breakdown();
		String prefix = "INR".equalsIgnoreCase(bill.currency()) ? "₹" : bill.currency() + " ";
		var terms = bill.planTerms();
		var usage = bill.usage();
		// Older bills may not have saved their plan terms or usage; for those only the charges are sent.
		boolean hasUsage = terms != null && usage != null;
		boolean hasCalls = terms == null || terms.includedCallMinutes() > 0 || terms.extraCallRatePerMinute().signum() > 0;
		boolean hasRoaming = terms == null || terms.roamingRatePerDay().signum() > 0;

		var facts = new ArrayList<String>();
		facts.add("Month: " + bill.billingMonthLabel());
		if (bill.cycleStart() != null && bill.cycleEnd() != null) {
			facts.add("Billing cycle: %s to %s".formatted(DAY.format(bill.cycleStart()), DAY.format(bill.cycleEnd())));
		}
		// The GST goes on the total line so the explanation says the total includes it.
		String total = "Total: " + money(prefix, bill.totalAmount());
		if (charges.totalTax() != null) total += ", including " + money(prefix, charges.totalTax()) + " GST";
		facts.add(total);
		facts.add("Plan fee: " + money(prefix, charges.planFee()));
		if (hasUsage) {
			facts.add(allowanceFact("Data", "GB", usage.dataUsedGb(), terms.includedDataGb(),
					charges.extraData(), charges.extraDataCharge(), prefix));
		} else {
			facts.add("Extra data: " + money(prefix, charges.extraDataCharge()));
		}
		if (hasCalls && hasUsage) {
			facts.add(allowanceFact("Calls", "minutes", BigDecimal.valueOf(usage.callMinutesUsed()), terms.includedCallMinutes(),
					charges.extraCalls(), charges.extraCallCharge(), prefix));
		} else if (hasCalls) {
			facts.add("Extra calls: " + money(prefix, charges.extraCallCharge()));
		}
		if (hasRoaming && hasUsage && usage.roamingDays() > 0) {
			facts.add("Roaming: %d %s at %s per day = %s".formatted(usage.roamingDays(), usage.roamingDays() == 1 ? "day" : "days",
					money(prefix, charges.roaming().unitRate()), money(prefix, charges.roamingCharge())));
		} else if (hasRoaming && !hasUsage) {
			facts.add("Roaming: " + money(prefix, charges.roamingCharge()));
		}
		previous.ifPresent(last -> {
			facts.add(lastMonthFact(bill, last, prefix));
			changesFact(bill, last, prefix).ifPresent(facts::add);
		});

		return String.join("\n", facts);
	}

	/**
	 * Requests an explanation of the facts, after the example conversations.
	 *
	 * @param facts the bill's facts, from {@link #facts(Bill, Optional)}
	 * @return the completion returned by the provider
	 */
	private ChatCompletion generate(String facts) {
		var request = ChatCompletionCreateParams.builder().model(model).store(false).addSystemMessage(ExplanationPrompt.SYSTEM);
		// Each example is a user message with its facts and an assistant message with the wanted reply,
		// so the model sees finished explanations before it writes the real one.
		for (var example : ExplanationPrompt.EXAMPLES) {
			request.addUserMessage(example.facts()).addAssistantMessage(example.reply());
		}
		request.addUserMessage(facts);
		return client.chat().completions().create(request.build());
	}

	/**
	 * Describes usage against an allowance, for example
	 * {@code Data: 15 GB used of 12 GB included; 3 GB extra at ₹50.00 per GB = ₹150.00}.
	 */
	private static String allowanceFact(String name, String unit, BigDecimal used, int included,
			Bill.UsageCharge extra, BigDecimal charge, String prefix) {
		String fact = "%s: %s %s used of %d %s included".formatted(name, quantity(used), unit, included, unit);
		if (charge.signum() == 0) return fact + "; no extra charge";
		// "minutes" becomes "per minute"; "GB" stays "per GB".
		String perUnit = unit.endsWith("s") ? unit.substring(0, unit.length() - 1) : unit;
		return fact + "; %s %s extra at %s per %s = %s".formatted(quantity(extra.quantity()), unit,
				money(prefix, extra.unitRate()), perUnit, money(prefix, charge));
	}

	/**
	 * Describes last month's bill and how this month's total compares, for example
	 * {@code Last month (Sep 2026): total ₹599.00, with extra data ₹50.00. This month's total is ₹250.00 higher}.
	 * The difference is calculated here so the model never has to do arithmetic.
	 */
	private static String lastMonthFact(Bill bill, Bill last, String prefix) {
		var charges = last.breakdown();
		var extras = new ArrayList<String>();
		if (charges.extraDataCharge().signum() > 0) extras.add("extra data " + money(prefix, charges.extraDataCharge()));
		if (charges.extraCallCharge().signum() > 0) extras.add("extra calls " + money(prefix, charges.extraCallCharge()));
		if (charges.roamingCharge().signum() > 0) extras.add("roaming " + money(prefix, charges.roamingCharge()));
		String fact = "Last month (%s): total %s, %s".formatted(last.billingMonthLabel(), money(prefix, last.totalAmount()),
				extras.isEmpty() ? "with no extra charges" : "with " + String.join(", ", extras));
		int change = bill.totalAmount().compareTo(last.totalAmount());
		if (change == 0) return fact + ". This month's total is the same as last month";
		var difference = bill.totalAmount().subtract(last.totalAmount()).abs();
		return fact + ". This month's total is %s %s".formatted(money(prefix, difference), change > 0 ? "higher" : "lower");
	}

	/**
	 * Lists how each charge changed from last month, biggest change first, for example
	 * {@code Changes from last month: roaming up ₹200.00, extra data up ₹100.00, extra calls down ₹50.00}.
	 * Calculated here so the model does not have to work out which charges rose or fell.
	 * GST is included when both bills have it, so the changes add up to the difference in totals.
	 *
	 * @return the fact, or empty if no charge changed
	 */
	private static Optional<String> changesFact(Bill bill, Bill last, String prefix) {
		var now = bill.breakdown();
		var before = last.breakdown();
		var differences = new LinkedHashMap<String, BigDecimal>();
		differences.put("plan fee", now.planFee().subtract(before.planFee()));
		differences.put("extra data", now.extraDataCharge().subtract(before.extraDataCharge()));
		differences.put("extra calls", now.extraCallCharge().subtract(before.extraCallCharge()));
		differences.put("roaming", now.roamingCharge().subtract(before.roamingCharge()));
		if (now.totalTax() != null && before.totalTax() != null) {
			differences.put("GST", now.totalTax().subtract(before.totalTax()));
		}
		var changes = differences.entrySet().stream()
				.filter(change -> change.getValue().signum() != 0)
				.sorted(Comparator.comparing((Map.Entry<String, BigDecimal> change) -> change.getValue().abs()).reversed())
				.map(change -> "%s %s %s".formatted(change.getKey(), change.getValue().signum() > 0 ? "up" : "down",
						money(prefix, change.getValue().abs())))
				.toList();
		if (changes.isEmpty()) return Optional.empty();
		return Optional.of("Changes from last month: " + String.join(", ", changes));
	}

	/** Writes a usage quantity without trailing zeros, for example 15 rather than 15.00. */
	private static String quantity(BigDecimal value) {
		return value.stripTrailingZeros().toPlainString();
	}

	/**
	 * Writes an amount with two decimal places and Indian digit grouping, the same as the dashboard's
	 * en-IN formatting: ₹1,001.82 and ₹1,00,000.00.
	 */
	private static String money(String prefix, BigDecimal amount) {
		String plain = amount.setScale(2, RoundingMode.HALF_UP).toPlainString();
		int point = plain.indexOf('.');
		// The last three digits form one group, then every two digits before them.
		String whole = plain.substring(0, point).replaceAll("(?<=\\d)(?=(?:\\d{2})*\\d{3}$)", ",");
		return prefix + whole + plain.substring(point);
	}

	/**
	 * Creates the error returned when explanation processing is unavailable.
	 *
	 * @return an HTTP 503 exception
	 */
	private static ResponseStatusException unavailable() {
		return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Could not explain this bill. Try again later.");
	}
}
