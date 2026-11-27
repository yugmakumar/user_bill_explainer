package com.example.billing.service;

import org.springframework.web.server.ResponseStatusException;

import com.example.billing.model.Bill;

/** Generates and stores explanations for issued bills. */
public interface ExplanationService {
	/**
	 * Looks for a successful explanation for this bill ID and calls {@link #explain(Bill)}
	 * only when one is missing.
	 *
	 * @param bill the issued bill to explain
	 * @throws ResponseStatusException if the generation attempt fails
	 */
	void explainIfMissing(Bill bill);

	/**
	 * Starts a new generation attempt even if the bill already has an explanation.
	 * Marks the explanation as successful after it passes checks for personal information
	 * and content moderation.
	 *
	 * @param bill the issued bill whose month and charges are used to generate the explanation
	 * @throws ResponseStatusException with HTTP 422 if the text is flagged, or HTTP 503
	 *         if generation, checking, or saving the attempt fails
	 */
	void explain(Bill bill);
}
