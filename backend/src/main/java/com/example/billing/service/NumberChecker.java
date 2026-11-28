package com.example.billing.service;

import java.math.BigDecimal;
import java.text.Normalizer;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Checks that every number in a generated explanation appears in the facts sent to the model,
 * so an explanation with a made-up or miscalculated amount is never shown to the customer.
 * <p>
 * Numbers are compared by value, so ₹1,001.82, 1001.82 and ₹1001.820 all match a fact of ₹1,001.82.
 * Amounts, usage (GB, minutes, days) and years are all checked.
 * <p>
 * Limitations: the check only confirms that a number exists somewhere in the facts, not that it is
 * attached to the right fact. When two facts share a number (for example a ₹50.00 rate per GB and a
 * ₹50.00 call charge), a reply that swaps them still passes. Numbers written as words ("two days")
 * are not checked.
 * <p>
 * Future enhancement: send each fact with a placeholder name (for example {@code {roaming_charge}})
 * and have the model write the names instead of numbers, then replace them with the values in Java.
 * The model then never writes a number, so no number can be wrong, and an unknown name fails the attempt.
 */
final class NumberChecker {
	// A number with optional separators and decimals: 3, 2026, 1,001.82, 1,00,001.50.
	// The decimal part needs a digit after the point, so a sentence's full stop is not included.
	private static final Pattern NUMBER = Pattern.compile("\\d[\\d,]*(?:\\.\\d+)?");

	private NumberChecker() {
	}

	/**
	 * Finds the first number in the reply that is not in the facts.
	 *
	 * @param reply the explanation returned by the model
	 * @param facts the facts sent to the model for this bill (not the examples)
	 * @return the number as written in the reply, or empty if every number is in the facts
	 */
	static Optional<String> findUnsupported(String reply, String facts) {
		Set<BigDecimal> allowed = NUMBER.matcher(normalize(facts)).results()
				.map(match -> value(match.group())).collect(Collectors.toSet());
		return NUMBER.matcher(normalize(reply)).results()
				.map(match -> match.group())
				.filter(number -> !allowed.contains(value(number)))
				.findFirst();
	}

	/** Turns full-width and other look-alike digits into plain ones, as {@link PiiChecker} does. */
	private static String normalize(String text) {
		return Normalizer.normalize(text, Normalizer.Form.NFKC);
	}

	/** Reads a matched number without its separators, ignoring trailing zeros so 849 equals 849.00. */
	private static BigDecimal value(String number) {
		return new BigDecimal(number.replace(",", "")).stripTrailingZeros();
	}
}
