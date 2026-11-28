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
import java.util.List;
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

	private static final String PROMPT_VERSION = "v8";
	// The facts already contain every number the explanation may use (overage, rates, the change from
	// last month), so the model only has to explain them, never calculate.
	private static final String PROMPT = """
			You are a friendly billing assistant. Explain the customer's bill to them in plain language, \
			speaking to them directly as "you". Write 3 to 4 short sentences of plain text, with no lists or headings.
			- Start with the month's total, saying it includes GST and how much when the GST is supplied, and the \
			single biggest reason it is above the plan fee, or say that it is just the plan fee. Do not list every charge.
			- If last month is supplied, say whether the total went up or down and by how much, and explain it with \
			the changes from last month, biggest first. A charge that went down lowered the bill.
			- If usage went over an allowance, say by how much and what the extra usage cost. Do not dwell on \
			usage that stayed within the allowance.
			- If there were extra charges, end with one short practical tip to avoid them, without naming any plan, \
			price or offer that is not supplied.
			Rules:
			- Use only the supplied facts. Do not calculate new amounts or mention charges that are not supplied.
			- Copy each amount exactly as supplied, including its currency and both decimal places.
			- Write months exactly as supplied, using the abbreviated English month and four-digit year.
			- Never mention IDs, phone numbers or other personal details.
			The example conversations show the style only: never use their amounts or months.
			""";

	/** A made-up bill's facts and the explanation we want for it, sent before the real bill to show the style. */
	private record Example(String facts, String reply) {}

	// Made-up bills with no IDs or personal details. Their amounts follow the real calculation (18% GST)
	// so the model never sees an example that contradicts the rules.
	private static final List<Example> EXAMPLES = List.of(
			// Over the data allowance, with roaming, and higher than last month.
			new Example("""
					Month: Mar 2026
					Billing cycle: 1 Mar 2026 to 31 Mar 2026
					Total: ₹824.82, including ₹125.82 GST
					Plan fee: ₹399.00
					Data: 14 GB used of 10 GB included; 4 GB extra at ₹40.00 per GB = ₹160.00
					Calls: 60 minutes used of 300 minutes included; no extra charge
					Roaming: 1 day at ₹140.00 per day = ₹140.00
					Last month (Feb 2026): total ₹470.82, with no extra charges. This month's total is ₹354.00 higher
					Changes from last month: extra data up ₹160.00, roaming up ₹140.00, GST up ₹54.00""",
					"Your Mar 2026 bill is ₹824.82 including ₹125.82 GST, and most of it beyond your ₹399.00 plan fee comes from going 4 GB over "
							+ "your data allowance, which added ₹160.00. A day of roaming added another ₹140.00, so your total "
							+ "is ₹354.00 higher than Feb 2026, when you had no extra charges. Your calls stayed well within your "
							+ "plan. If you often go past 10 GB, checking your data use mid-month can help you avoid these charges."),
			// Only the plan fee and tax, and lower than last month: no tip.
			new Example("""
					Month: Jun 2026
					Billing cycle: 1 Jun 2026 to 30 Jun 2026
					Total: ₹470.82, including ₹71.82 GST
					Plan fee: ₹399.00
					Data: 8 GB used of 10 GB included; no extra charge
					Calls: 120 minutes used of 300 minutes included; no extra charge
					Last month (May 2026): total ₹565.22, with extra data ₹80.00. This month's total is ₹94.40 lower
					Changes from last month: extra data down ₹80.00, GST down ₹14.40""",
					"Your Jun 2026 bill is ₹470.82, which is just your ₹399.00 plan fee plus ₹71.82 GST. That is ₹94.40 lower "
							+ "than May 2026, because you stayed within your data allowance this time and avoided the ₹80.00 "
							+ "extra data charge. Your calls were also well within your plan."),
			// Roaming is the main extra charge, and there is no last month to compare with.
			new Example("""
					Month: Aug 2026
					Billing cycle: 1 Aug 2026 to 31 Aug 2026
					Total: ₹1,119.82, including ₹170.82 GST
					Plan fee: ₹599.00
					Data: 18 GB used of 20 GB included; no extra charge
					Calls: 450 minutes used of 400 minutes included; 50 minutes extra at ₹1.00 per minute = ₹50.00
					Roaming: 3 days at ₹100.00 per day = ₹300.00""",
					"Your Aug 2026 bill is ₹1,119.82 including ₹170.82 GST, and the biggest addition to your ₹599.00 plan fee is ₹300.00 for 3 days "
							+ "of roaming. You also went 50 minutes over your call allowance, which added ₹50.00, while your data "
							+ "stayed within your plan. If you travel often, checking roaming rates before your trip can help keep "
							+ "your bill down."));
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
				id, bill.billId(), model, PROMPT_VERSION);

		String usedModel = model;
		String facts = null;
		String text = null;
		String errorCode = null;
		if (client == null) {
			errorCode = "MISSING_API_KEY";
		} else {
			try {
				var previous = findPreviousBill(bill, id);
				// Kept so the reply's numbers can be checked against exactly what the model was given.
				facts = facts(bill, previous);
				var response = generate(facts);
				text = response.choices().stream()
						.filter(choice -> ChatCompletion.Choice.FinishReason.STOP.equals(choice.finishReason()))
						.flatMap(choice -> choice.message().content().stream())
						.filter(value -> !value.isBlank()).findFirst().orElse(null);
				if (text == null) errorCode = "EMPTY_RESPONSE";
				else usedModel = response.model();
			} catch (RuntimeException ex) {
				errorCode = ex instanceof OpenAIException ? "PROVIDER_ERROR" : "GENERATION_ERROR";
				log.error("Bill explanation exception: generationId={} exception={} httpStatus={}", id,
						ex.getClass().getSimpleName(), ex instanceof OpenAIServiceException error ? error.statusCode() : "none");
			}
		}

		String piiStatus = "NOT_CHECKED";
		String piiVersion = null;
		if (errorCode == null) {
			piiVersion = PiiChecker.VERSION;
			try {
				var detected = PiiChecker.detect(text);
				if (detected.isPresent()) {
					piiStatus = "DETECTED";
					errorCode = "PII_DETECTED";
					log.warn("Bill explanation blocked: generationId={} category={}", id, detected.get());
				} else {
					piiStatus = "CLEAR";
				}
			} catch (RuntimeException ex) {
				piiStatus = "UNAVAILABLE";
				errorCode = "PII_CHECK_UNAVAILABLE";
				log.error("Bill PII check failed: generationId={} exception={}", id, ex.getClass().getSimpleName());
			}
		}

		// Every number in the reply must appear in this bill's facts. Runs after the PII check, so a reply
		// that contains personal details (often numbers) is still recorded as PII_DETECTED.
		// A mismatch returns 503 like other failures: generating the bill again will usually succeed.
		if (errorCode == null) {
			var unsupported = NumberChecker.findUnsupported(text, facts);
			if (unsupported.isPresent()) {
				errorCode = "NUMBER_MISMATCH";
				// A bill amount or usage figure is not personal data, and seeing it helps tune the prompt.
				log.warn("Bill explanation blocked: generationId={} unsupportedNumber={}", id, unsupported.get());
			}
		}

		var attempt = new Attempt(id, bill.billId(), PROMPT_VERSION, usedModel, startedAt, errorCode == null ? null : Instant.now(),
				errorCode == null ? "PENDING_MODERATION" : "FAILED", errorCode == null ? text : null, errorCode, null, piiStatus, piiVersion);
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
		log.info("Bill explanation completed: generationId={} model={} durationMs={}", id, usedModel, durationMs);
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
		var request = ChatCompletionCreateParams.builder().model(model).store(false).addSystemMessage(PROMPT);
		// Each example is a user message with its facts and an assistant message with the wanted reply,
		// so the model sees finished explanations before it writes the real one.
		for (var example : EXAMPLES) {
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
