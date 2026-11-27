package com.example.billing.model;

public record User(
		Long id,
		String email,
        String passwordHash,
		String userId,
		String name,
		Boolean enabled,
		Integer cycleStartDay,
		String role) {}
