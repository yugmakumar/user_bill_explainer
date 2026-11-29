package com.example.billing.repository;

import java.util.List;
import java.util.Optional;

import org.springframework.cache.annotation.Cacheable;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import com.example.billing.dto.ActiveUser;
import com.example.billing.model.User;

@Repository
public class UserRepository {
	private static final String SELECT_USER = """
			SELECT id, email, password_hash, user_id, name, enabled, cycle_start_day, role
			FROM app_user
			""";

	private static final RowMapper<User> USER_MAPPER = (row, index) -> new User(
			row.getLong("id"), row.getString("email"), row.getString("password_hash"),
			row.getString("user_id"), row.getString("name"), row.getBoolean("enabled"),
			row.getInt("cycle_start_day"), row.getString("role"));

	private final JdbcClient db;

	public UserRepository(JdbcClient db) {
		this.db = db;
	}

	public Optional<User> findByUserId(String userId) {
		return db.sql(SELECT_USER + "WHERE user_id = ?")
				.param(userId).query(USER_MAPPER).optional();
	}

	public List<ActiveUser> findActiveUsers() {
		return db.sql("SELECT user_id, name FROM app_user WHERE enabled = true ORDER BY name, user_id")
				.query((row, index) -> new ActiveUser(row.getString("user_id"), row.getString("name")))
				.list();
	}

	@Cacheable(cacheNames = "usersByEmail", key = "#email.toLowerCase()", unless = "#result == null")
	public Optional<User> findByEmail(String email) {
		return queryByEmail(email);
	}

	/** Uncached, so password resets and disabled accounts take effect at the next login. */
	public Optional<User> findByEmailForLogin(String email) {
		return queryByEmail(email);
	}

	private Optional<User> queryByEmail(String email) {
		return db.sql(SELECT_USER + "WHERE lower(email) = lower(?)")
				.param(email).query(USER_MAPPER).optional();
	}
}
