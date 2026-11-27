package com.example.billing.repository;

import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;

/** Keeps explanation attempts in a list, with the same rules as the SQL in BillExplanationRepository. */
public class InMemoryExplanationRepository extends BillExplanationRepository {
	public final List<Attempt> attempts = new CopyOnWriteArrayList<>();

	public InMemoryExplanationRepository() {
		super(null);
	}

	@Override
	public Optional<String> latestSuccessfulExplanation(String billId) {
		return attempts.stream()
				.filter(a -> a.billId().equals(billId) && "SUCCESS".equals(a.status()) && "CLEAR".equals(a.piiStatus()))
				.max(Comparator.comparing(Attempt::finishedAt))
				.map(Attempt::explanation);
	}

	@Override
	public void append(Attempt attempt) {
		attempts.add(attempt);
	}

	@Override
	public synchronized void finishModeration(Attempt attempt) {
		for (int i = 0; i < attempts.size(); i++) {
			var saved = attempts.get(i);
			if (saved.attemptId().equals(attempt.attemptId()) && "PENDING_MODERATION".equals(saved.status())) {
				attempts.set(i, attempt);
				return;
			}
		}
		throw new IllegalStateException("Pending moderation attempt missing: " + attempt.attemptId());
	}
}
