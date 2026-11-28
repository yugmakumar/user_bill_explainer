package com.example.billing.service;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class NumberCheckerTests {
	private static final String FACTS = """
			Month: Oct 2026
			Billing cycle: 1 Oct 2026 to 31 Oct 2026
			Total: ₹1,001.82, including ₹152.82 GST
			Plan fee: ₹499.00
			Data: 15 GB used of 12 GB included; 3 GB extra at ₹50.00 per GB = ₹150.00
			Roaming: 2 days at ₹100.00 per day = ₹200.00
			Last month (Sep 2026): total ₹706.82, with extra data ₹50.00. This month's total is ₹295.00 higher""";

	/** Checks that a reply copying the facts passes, including months, years and usage. */
	@Test
	void allowsNumbersCopiedFromTheFacts() {
		assertThat(NumberChecker.findUnsupported("Your Oct 2026 bill is ₹1,001.82 including ₹152.82 GST. "
				+ "You used 15 GB, 3 GB over your 12 GB allowance, and roamed for 2 days. That is ₹295.00 higher "
				+ "than Sep 2026.", FACTS)).isEmpty();
	}

	/** Checks that numbers match by value, whatever separators, symbol or trailing zeros the reply uses. */
	@Test
	void comparesNumbersByValue() {
		assertThat(NumberChecker.findUnsupported("₹1001.82, 1,001.82, ₹499, 200 and ₹150.0.", FACTS)).isEmpty();
	}

	/** Checks that a made-up or miscalculated amount fails, and is returned as written. */
	@Test
	void findsAmountsThatAreNotInTheFacts() {
		assertThat(NumberChecker.findUnsupported("Your bill is ₹1,001.80.", FACTS)).contains("1,001.80");
		// ₹250.00 is the change before GST: the model calculated it, the facts never said it.
		assertThat(NumberChecker.findUnsupported("Charges rose by ₹250.00.", FACTS)).contains("250.00");
		// ₹824.82 is from one of the example conversations, not this bill.
		assertThat(NumberChecker.findUnsupported("Your bill is ₹824.82.", FACTS)).contains("824.82");
	}

	/** Checks that wrong usage and numbers the model adds itself, such as the GST rate, fail too. */
	@Test
	void findsUsageAndOtherNumbersThatAreNotInTheFacts() {
		assertThat(NumberChecker.findUnsupported("You went 4 GB over.", FACTS)).contains("4");
		assertThat(NumberChecker.findUnsupported("GST is charged at 18%.", FACTS)).contains("18");
	}
}
