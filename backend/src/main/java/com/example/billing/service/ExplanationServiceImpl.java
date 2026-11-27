package com.example.billing.service;

import java.time.Instant;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import com.example.billing.model.Bill;
import com.example.billing.repository.BillExplanationRepository;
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

	private static final String PROMPT_VERSION = "v2";
	private static final String PROMPT = "Explain this bill in two short sentences using only the supplied amounts. "
			+ "Write the billing month exactly as supplied, using the abbreviated English month and four-digit year.";

	private final OpenAIClient client;
	private final String model;
	private final BillExplanationRepository history;

	@Autowired
	public ExplanationServiceImpl(@Value("${OPENAI_API_KEY:}") String apiKey,
			@Value("${billing.explanation.model}") String model,
			@Value("${billing.explanation.timeout}") Duration timeout, BillExplanationRepository history) {
		this(apiKey.isBlank() ? null : OpenAIOkHttpClient.builder()
				.apiKey(apiKey.strip()).timeout(timeout).maxRetries(0).build(), model, history);
	}

	ExplanationServiceImpl(OpenAIClient client, String model, BillExplanationRepository history) {
		this.client = client;
		this.model = model;
		this.history = history;
	}

	@Override
	public void explainIfMissing(Bill bill) {
		if (history.latestSuccessfulExplanation(bill.billId()).isEmpty()) {
			explain(bill);
		}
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
		String text = null;
		String errorCode = null;
		if (client == null) {
			errorCode = "MISSING_API_KEY";
		} else {
			try {
				var response = generate(bill);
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
	 * Requests an explanation using the bill's month, currency, total, and charge breakdown.
	 *
	 * @param bill the bill supplying the facts for the prompt
	 * @return the completion returned by the provider
	 */
	private ChatCompletion generate(Bill bill) {
		var charges = bill.breakdown();
		String facts = "Month: %s. Currency: %s. Total: %s. Plan: %s. Extra data: %s. Extra calls: %s. Roaming: %s."
				.formatted(bill.billingMonthLabel(), bill.currency(), bill.totalAmount(), charges.planFee(),
						charges.extraDataCharge(), charges.extraCallCharge(), charges.roamingCharge());
		var request = ChatCompletionCreateParams.builder().model(model).store(false)
				.addSystemMessage(PROMPT)
				.addUserMessage(facts).build();
		return client.chat().completions().create(request);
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
