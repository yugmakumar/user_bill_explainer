package com.example.billing.repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class BillExplanationRepository {
	public record Attempt(UUID attemptId, String billId, String promptVersion, String model,
			Instant startedAt, Instant finishedAt, String status, String explanation, String errorCode, String moderationModel,
			String piiStatus, String piiCheckVersion) {
		public Attempt afterModeration(String moderationModel, String errorCode) {
			return new Attempt(attemptId, billId, promptVersion, model, startedAt, Instant.now(),
					errorCode == null ? "SUCCESS" : "FAILED", explanation, errorCode, moderationModel, piiStatus, piiCheckVersion);
		}
	}

	private final JdbcClient db;

	public BillExplanationRepository(JdbcClient db) {
		this.db = db;
	}

	public Optional<String> latestSuccessfulExplanation(String billId) {
		return db.sql("""
				SELECT explanation FROM bill_explanation_attempts
				WHERE bill_id = ? AND status = 'SUCCESS' AND pii_status = 'CLEAR'
				ORDER BY finished_at DESC
				LIMIT 1
				""").param(billId).query(String.class).optional();
	}

	public void append(Attempt a) {
		db.sql("""
				INSERT INTO bill_explanation_attempts (attempt_id, bill_id, prompt_version, model, started_at, finished_at,
				       status, explanation, error_code, moderation_model, pii_status, pii_check_version)
				VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
				""").params(a.attemptId(), a.billId(), a.promptVersion(), a.model(), timestamp(a.startedAt()),
						timestamp(a.finishedAt()), a.status(), a.explanation(), a.errorCode(), a.moderationModel(),
						a.piiStatus(), a.piiCheckVersion())
				.update();
	}

	public void finishModeration(Attempt a) {
		int updated = db.sql("""
				UPDATE bill_explanation_attempts
				SET finished_at = ?, status = ?, error_code = ?, moderation_model = ?
				WHERE attempt_id = ? AND status = 'PENDING_MODERATION'
				""").params(timestamp(a.finishedAt()), a.status(), a.errorCode(), a.moderationModel(), a.attemptId())
				.update();
		if (updated == 0) throw new IllegalStateException("Pending moderation attempt missing: " + a.attemptId());
	}

	private static Timestamp timestamp(Instant instant) {
		return instant == null ? null : Timestamp.from(instant);
	}
}
