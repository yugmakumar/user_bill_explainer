package com.example.billing.service;

import java.text.Normalizer;
import java.util.Optional;
import java.util.regex.Pattern;

import org.apache.commons.validator.routines.checkdigit.CheckDigit;
import org.apache.commons.validator.routines.checkdigit.LuhnCheckDigit;
import org.apache.commons.validator.routines.checkdigit.VerhoeffCheckDigit;

final class PiiChecker {
	static final String VERSION = "v1";

	enum Category { EMAIL, INDIAN_MOBILE, PAN, AADHAAR, PAYMENT_CARD, USER_ID, BILL_ID }

	private static final Pattern EMAIL = Pattern.compile("[\\w.%+'-]{1,64}@[\\w-]+(?:\\.[\\w-]+)+");
	private static final Pattern USER = Pattern.compile("(?i)\\bCUST-\\d{3}\\b");
	private static final Pattern BILL = Pattern.compile("(?i)\\bBILL-\\d{4}-(?:0[1-9]|1[0-2])-\\d{3}\\b");
	private static final Pattern PAN = Pattern.compile("(?i)\\b[A-Z]{5}\\d{4}[A-Z]\\b");
	private static final Pattern AADHAAR = Pattern.compile("(?<!\\d)[2-9]\\d{3}[ -]?\\d{4}[ -]?\\d{4}(?!\\d)");
	private static final Pattern CARD = Pattern.compile("(?<!\\d)\\d(?:[ -]?\\d){12,18}(?!\\d)");
	private static final Pattern MOBILE = Pattern.compile("(?<!\\d)(?:(?:\\+?91|0)[ -]?)?[6-9](?:[ -]?\\d){9}(?!\\d)");

	static Optional<Category> detect(String reply) {
		String text = Normalizer.normalize(reply, Normalizer.Form.NFKC);
		if (EMAIL.matcher(text).find()) return Optional.of(Category.EMAIL);
		if (USER.matcher(text).find()) return Optional.of(Category.USER_ID);
		if (BILL.matcher(text).find()) return Optional.of(Category.BILL_ID);
		if (PAN.matcher(text).find()) return Optional.of(Category.PAN);
		if (hasValidNumber(text, AADHAAR, VerhoeffCheckDigit.VERHOEFF_CHECK_DIGIT)) return Optional.of(Category.AADHAAR);
		if (hasValidNumber(text, CARD, LuhnCheckDigit.LUHN_CHECK_DIGIT)) return Optional.of(Category.PAYMENT_CARD);
		if (MOBILE.matcher(text).find()) return Optional.of(Category.INDIAN_MOBILE);
		return Optional.empty();
	}

	private static boolean hasValidNumber(String text, Pattern pattern, CheckDigit checksum) {
		var matches = pattern.matcher(text);
		while (matches.find()) {
			String digits = matches.group().replace(" ", "").replace("-", "");
			if (checksum.isValid(digits)) return true;
		}
		return false;
	}
}
