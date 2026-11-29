package com.example.billing.service;

import java.util.List;
import com.example.billing.dto.ActiveUser;
import com.example.billing.security.RolePermissions;

import com.example.billing.model.User;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.stereotype.Service;

import com.example.billing.repository.UserRepository;

@Service
public class UserDetailsServiceImpl implements UserDetailsService {
	private final UserRepository users;

	public UserDetailsServiceImpl(UserRepository users) {
		this.users = users;
	}

	public User getUserByEmail(String email) {
		return users.findByEmail(email)
				.filter(account -> Boolean.TRUE.equals(account.enabled()))
				.orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED));
	}

	public List<ActiveUser> getActiveUsers(String operatorEmail) {
		getUserByEmail(operatorEmail);
		return users.findActiveUsers();
	}

	public User getActiveUserById(String userId) {
		return users.findByUserId(userId)
				.filter(account -> Boolean.TRUE.equals(account.enabled()))
				.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "The selected user is no longer available."));
	}

	@Override
	public UserDetails loadUserByUsername(String email) {
		var account = users.findByEmailForLogin(email)
				.orElseThrow(() -> new UsernameNotFoundException("User not found"));
		// Resolve grants at login so the API and UI use the same session authorities.
		return org.springframework.security.core.userdetails.User.withUsername(account.email())
				.password(account.passwordHash())
				.disabled(!Boolean.TRUE.equals(account.enabled()))
				.authorities(RolePermissions.authoritiesFor(account.role()))
				.build();
	}
}
