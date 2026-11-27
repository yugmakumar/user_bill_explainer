package com.example.billing.service;

import java.util.Arrays;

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

	@Override
	public UserDetails loadUserByUsername(String email) {
		var account = users.findByEmail(email)
				.orElseThrow(() -> new UsernameNotFoundException("User not found"));
		String[] roles = Arrays.stream(account.role().split(","))
				.map(String::trim)
				.filter(role -> !role.isEmpty())
				.toArray(String[]::new);
		return org.springframework.security.core.userdetails.User.withUsername(account.email())
				.password(account.passwordHash())
				.disabled(!Boolean.TRUE.equals(account.enabled()))
				.roles(roles)
				.build();
	}
}
