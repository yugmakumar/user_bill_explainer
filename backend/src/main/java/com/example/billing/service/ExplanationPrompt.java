package com.example.billing.service;

import java.util.List;

/**
 * The instructions and example conversations sent to the model before each bill's facts.
 * Change {@link #VERSION} with any change to the text, so each saved attempt records which prompt wrote it.
 */
final class ExplanationPrompt {
	static final String VERSION = "v8";
	// The facts already contain every number the explanation may use (overage, rates, the change from
	// last month), so the model only has to explain them, never calculate.
	static final String SYSTEM = """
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
	record Example(String facts, String reply) {}

	// Made-up bills with no IDs or personal details. Their amounts follow the real calculation (18% GST)
	// so the model never sees an example that contradicts the rules.
	static final List<Example> EXAMPLES = List.of(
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

	private ExplanationPrompt() {
	}
}
