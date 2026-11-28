package com.example.billing.service;

import static com.example.billing.repository.IssuedBillFixture.sampleBills;
import static com.example.billing.repository.IssuedBillFixture.stubBillStore;
import java.time.YearMonth;
import java.util.List;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.slf4j.LoggerFactory;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import com.example.billing.model.Bill;
import com.example.billing.model.PlanTerms;
import java.math.BigDecimal;
import com.example.billing.repository.InMemoryExplanationRepository;
import com.example.billing.repository.BillingRepositoryImpl;
import org.springframework.jdbc.core.simple.JdbcClient;
import com.openai.client.OpenAIClient;
import com.openai.models.chat.completions.ChatCompletion;
import com.openai.models.chat.completions.ChatCompletionCreateParams;
import com.openai.models.chat.completions.ChatCompletionMessage;
import com.openai.models.moderations.Moderation;
import com.openai.models.moderations.ModerationCreateParams;
import com.openai.models.moderations.ModerationCreateResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class ExplanationServiceTests {
	private final JsonMapper mapper = JsonMapper.builder().build();
	private final OpenAIClient client = mock(OpenAIClient.class, RETURNS_DEEP_STUBS);
	private InMemoryExplanationRepository history;
	private ExplanationService service;
	private Bill bill;

	@BeforeEach
	void setUp() {
		history = spy(new InMemoryExplanationRepository());
		var repository = spy(new BillingRepositoryImpl(mapper, mock(JdbcClient.class)));
		stubBillStore(repository, sampleBills(mapper));
		service = new ExplanationServiceImpl(client, "requested-model", history, repository);
		bill = repository.findIssuedBill("CUST-001", YearMonth.of(2026, 10)).orElseThrow();
	}

	private ChatCompletion reply(String text) {
		var choice = ChatCompletion.Choice.builder().index(0).finishReason(ChatCompletion.Choice.FinishReason.STOP)
				.message(ChatCompletionMessage.builder().content(text).build()).build();
		return ChatCompletion.builder().id("sample").created(1).model("returned-model").addChoice(choice).build();
	}

	private ModerationCreateResponse verdict(boolean flagged) {
		var result = mock(Moderation.class);
		when(result.flagged()).thenReturn(flagged);
		var response = mock(ModerationCreateResponse.class);
		when(response.results()).thenReturn(List.of(result));
		return response;
	}

	/**
	 * Two explanations are saved for the same bill. The test simulates OpenAI moderation
	 * marking the second explanation as potentially harmful while the first is still pending.
	 * Both stay hidden until the first passes moderation, then only the first is shown.
	 */
	@Test
	void moderatesSavedTextAndUpdatesOverlappingAttemptsInPlace() throws Exception {
		String firstText = " Your bill is ₹849. ";
		String secondText = "Second response";
		when(client.chat().completions().create(any(ChatCompletionCreateParams.class)))
				.thenReturn(reply(firstText), reply(secondText));
		var firstPending = new CountDownLatch(1);
		var releaseFirst = new CountDownLatch(1);
		var approved = verdict(false);
		var flagged = verdict(true);
		when(client.moderations().create(any(ModerationCreateParams.class))).thenAnswer(call -> {
			var request = call.getArgument(0, ModerationCreateParams.class);
			var pending = history.attempts.get(history.attempts.size() - 1);
			assertThat(pending.status()).isEqualTo("PENDING_MODERATION");
			assertThat(pending.finishedAt()).isNull();
			assertThat(request.input().asString()).isEqualTo(pending.explanation());
			if (firstText.equals(request.input().asString())) {
				firstPending.countDown();
				assertThat(releaseFirst.await(5, TimeUnit.SECONDS)).isTrue();
				return approved;
			}
			return flagged;
		});
		try (var executor = Executors.newSingleThreadExecutor()) {
			var first = executor.submit(() -> service.explain(bill));
			try {
				assertThat(firstPending.await(5, TimeUnit.SECONDS)).isTrue();
				var id = history.attempts.get(0).attemptId();
				assertThat(history.latestSuccessfulExplanation(bill.billId())).isEmpty();
				assertStatus(422);
				assertThat(history.attempts.get(0).attemptId()).isEqualTo(id);
				var second = history.attempts.get(1);
				assertThat(second.attemptId()).isNotEqualTo(id);
				assertThat(second.status()).isEqualTo("FAILED");
				assertThat(second.errorCode()).isEqualTo("MODERATION_FLAGGED");
				assertThat(history.latestSuccessfulExplanation(bill.billId())).isEmpty();
			} finally {
				releaseFirst.countDown();
			}
			first.get();
		}
		assertThat(history.attempts).hasSize(2);
		var success = history.attempts.get(0);
		assertThat(success.piiStatus()).isEqualTo("CLEAR");
		assertThat(success.piiCheckVersion()).isEqualTo("v1");
		assertThat(success.status()).isEqualTo("SUCCESS");
		assertThat(success.model()).isEqualTo("returned-model");
		assertThat(success.moderationModel()).isEqualTo("omni-moderation-latest");
		assertThat(success.finishedAt()).isAfterOrEqualTo(success.startedAt());
		assertThat(history.latestSuccessfulExplanation(bill.billId())).contains(firstText);
	}

	/** Checks that the service blocks personal details before it can store, log, or send them for moderation. */
	@ParameterizedTest
	@CsvSource({
			"reader@example.test, EMAIL",
			"+91 98765-43210, INDIAN_MOBILE",
			"ABCDE1234F, PAN",
			"2345 6789 0124, AADHAAR",
			"4111 1111 1111 1111, PAYMENT_CARD",
			"CUST-987, USER_ID",
			"BILL-2026-09-987, BILL_ID"
	})
	void blocksDetectedValuesBeforeSavingOrModerating(String value, PiiChecker.Category category) {
		String replyText = "Your bill includes " + value + ".";
		assertThat(PiiChecker.detect(replyText)).contains(category);
		when(client.chat().completions().create(any(ChatCompletionCreateParams.class))).thenReturn(reply(replyText));
		var logger = (Logger) LoggerFactory.getLogger(ExplanationServiceImpl.class);
		var events = new ListAppender<ILoggingEvent>();
		events.start();
		logger.addAppender(events);
		try {
			assertStatus(422);
		} finally {
			logger.detachAppender(events);
			events.stop();
		}
		assertThat(events.list).extracting(ILoggingEvent::getFormattedMessage)
				.allSatisfy(message -> assertThat(message).doesNotContain(value));
		assertThat(history.attempts.toString()).doesNotContain(value);
		assertThat(history.attempts).hasSize(1);
		var record = history.attempts.get(0);
		assertThat(record.piiStatus()).isEqualTo("DETECTED");
		assertThat(record.status()).isEqualTo("FAILED");
		assertThat(record.errorCode()).isEqualTo("PII_DETECTED");
		assertThat(record.explanation()).isNull();
		assertThat(history.latestSuccessfulExplanation(bill.billId())).isEmpty();
		verify(client, never()).moderations();
	}

	/** Checks that a reply with a number not in the bill's facts is failed before it is saved or moderated. */
	@Test
	void blocksNumbersThatAreNotInTheFacts() {
		// The October bill's total is ₹849.00; ₹894.00 appears nowhere in its facts.
		when(client.chat().completions().create(any(ChatCompletionCreateParams.class)))
				.thenReturn(reply("Your Oct 2026 bill is ₹894.00."));

		assertStatus(503);

		assertThat(history.attempts).hasSize(1);
		var record = history.attempts.get(0);
		assertThat(record.status()).isEqualTo("FAILED");
		assertThat(record.errorCode()).isEqualTo("NUMBER_MISMATCH");
		assertThat(record.piiStatus()).isEqualTo("CLEAR");
		assertThat(record.explanation()).isNull();
		assertThat(history.latestSuccessfulExplanation(bill.billId())).isEmpty();
		verify(client, never()).moderations();
	}

	/** Checks that the privacy check allows normal bill text and numbers that fail the card or Aadhaar checksum. */
	@Test
	void allowsNormalBillingTextAndRejectsInvalidChecksumCandidatesAsMatches() {
		assertThat(PiiChecker.detect("Your 2026-10 bill is ₹849, including ₹200 for roaming.")).isEmpty();
		assertThat(PiiChecker.detect("4111111111111112 or 234567890125")).isEmpty();
	}

	/** Checks that a moderation timeout marks the attempt as failed and keeps the explanation hidden. */
	@Test
	void recordsUnavailableModerationAndKeepsAttemptHidden() {
		when(client.chat().completions().create(any(ChatCompletionCreateParams.class))).thenReturn(reply("Sample"));
		when(client.moderations().create(any(ModerationCreateParams.class))).thenThrow(new RuntimeException("timeout"));
		assertStatus(503);
		assertThat(history.attempts).hasSize(1);
		assertThat(history.attempts.get(0).errorCode()).isEqualTo("MODERATION_UNAVAILABLE");
		assertThat(history.attempts.get(0).status()).isEqualTo("FAILED");
		assertThat(history.latestSuccessfulExplanation(bill.billId())).isEmpty();
	}

	/** Checks that the service records a failed attempt and skips moderation when it cannot generate an explanation. */
	@Test
	void skipsModerationWhenGenerationFails() {
		when(client.chat().completions().create(any(ChatCompletionCreateParams.class))).thenThrow(new RuntimeException());
		assertStatus(503);
		assertThat(history.attempts.get(0).status()).isEqualTo("FAILED");
		verify(client, never()).moderations();
	}

	/** Checks that the service skips moderation when it cannot save the pending explanation. */
	@Test
	void skipsModerationWhenPendingSaveFails() {
		when(client.chat().completions().create(any(ChatCompletionCreateParams.class))).thenReturn(reply("Sample"));
		doThrow(new RuntimeException("insert failed")).when(history).append(any());
		assertStatus(503);
		assertThat(history.attempts).isEmpty();
		verify(client, never()).moderations();
	}

	/** Checks that the explanation stays pending and hidden when the service cannot save the moderation result. */
	@Test
	void keepsAttemptPendingWhenVerdictCannotBeSaved() {
		when(client.chat().completions().create(any(ChatCompletionCreateParams.class))).thenReturn(reply("Sample"));
		var approved = verdict(false);
		when(client.moderations().create(any(ModerationCreateParams.class))).thenReturn(approved);
		doThrow(new RuntimeException("update failed")).when(history).finishModeration(any());
		assertStatus(503);
		assertThat(history.attempts.get(0).status()).isEqualTo("PENDING_MODERATION");
		assertThat(history.latestSuccessfulExplanation(bill.billId())).isEmpty();
	}

	private void assertStatus(int status) {
		assertThatThrownBy(() -> service.explain(bill)).isInstanceOfSatisfying(ResponseStatusException.class,
				ex -> assertThat(ex.getStatusCode().value()).isEqualTo(status));
	}

	@Test
	void sendsRupeeAmountsWithTwoDecimalPlaces() {
		var request = org.mockito.ArgumentCaptor.forClass(ChatCompletionCreateParams.class);
		when(client.chat().completions().create(request.capture())).thenReturn(reply("Sample"));
		var approved = verdict(false);
		when(client.moderations().create(any(ModerationCreateParams.class))).thenReturn(approved);

		service.explain(bill);

		assertThat(request.getValue().messages().getLast().asUser().content().asText()).isEqualTo(
				"""
				Month: Oct 2026
				Billing cycle: 1 Oct 2026 to 31 Oct 2026
				Total: ₹849.00
				Plan fee: ₹499.00
				Data: 15 GB used of 12 GB included; 3 GB extra at ₹50.00 per GB = ₹150.00
				Calls: 80 minutes used of 100 minutes included; no extra charge
				Roaming: 2 days at ₹100.00 per day = ₹200.00
				Last month (Sep 2026): total ₹599.00, with extra data ₹50.00, extra calls ₹50.00. \
				This month's total is ₹250.00 higher
				Changes from last month: roaming up ₹200.00, extra data up ₹100.00, extra calls down ₹50.00""");
	}

	@Test
	void sendsExampleExplanationsBeforeTheBillAndGroupsLargeAmountsWithGst() {
		var request = org.mockito.ArgumentCaptor.forClass(ChatCompletionCreateParams.class);
		when(client.chat().completions().create(request.capture())).thenReturn(reply("Sample"));
		var approved = verdict(false);
		when(client.moderations().create(any(ModerationCreateParams.class))).thenReturn(approved);
		var charges = bill.breakdown();
		var withTax = new Bill.Breakdown(charges.planFee(), charges.extraDataCharge(), charges.extraCallCharge(),
				charges.roamingCharge(), charges.extraData(), charges.extraCalls(), charges.roaming(), charges.subtotal(),
				charges.cgst(), charges.sgst(), new BigDecimal("15254.47"));
		var largeBill = new Bill(bill.billId(), bill.userId(), bill.planId(), bill.billingMonth(), bill.currency(),
				new BigDecimal("100001.5"), bill.paymentStatus(), withTax, bill.cycleStart(), bill.cycleEnd(),
				bill.issuedAt(), bill.billStatus(), bill.planTerms(), bill.usage(), null, bill.revision());

		service.explain(largeBill);

		// System prompt, then three example user/assistant pairs, then the real bill.
		var messages = request.getValue().messages();
		assertThat(messages).hasSize(8);
		assertThat(messages.get(0).isSystem()).isTrue();
		for (int i = 1; i < 7; i += 2) {
			assertThat(messages.get(i).isUser()).isTrue();
			assertThat(messages.get(i + 1).isAssistant()).isTrue();
		}
		assertThat(messages.getLast().asUser().content().asText()).contains("Total: ₹1,00,001.50, including ₹15,254.47 GST")
				.contains("This month's total is ₹99,402.50 higher");
	}

	@Test
	void leavesOutCallsAndRoamingWhenThePlanHasNone() {
		var request = org.mockito.ArgumentCaptor.forClass(ChatCompletionCreateParams.class);
		when(client.chat().completions().create(request.capture())).thenReturn(reply("Sample"));
		var approved = verdict(false);
		when(client.moderations().create(any(ModerationCreateParams.class))).thenReturn(approved);
		var wifiTerms = new PlanTerms(new BigDecimal("1199"), 3300, new BigDecimal("50"), 0, BigDecimal.ZERO, BigDecimal.ZERO);
		var wifiBill = new Bill(bill.billId(), bill.userId(), "WIFI-1199", bill.billingMonth(), bill.currency(),
				bill.totalAmount(), bill.paymentStatus(), bill.breakdown(), bill.cycleStart(), bill.cycleEnd(),
				bill.issuedAt(), bill.billStatus(), wifiTerms, bill.usage(), null, bill.revision());

		service.explain(wifiBill);

		assertThat(request.getValue().messages().getLast().asUser().content().asText()).isEqualTo(
				"""
				Month: Oct 2026
				Billing cycle: 1 Oct 2026 to 31 Oct 2026
				Total: ₹849.00
				Plan fee: ₹499.00
				Data: 15 GB used of 3300 GB included; 3 GB extra at ₹50.00 per GB = ₹150.00""");
	}
}
