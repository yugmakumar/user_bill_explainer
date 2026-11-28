package com.example.billing.controller;

import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import com.example.billing.dto.DashboardResponse;
import com.example.billing.security.RolePermissions;
import com.example.billing.service.DashboardService;

@RestController
public class DashboardController {
	private final DashboardService dashboard;

	public DashboardController(DashboardService dashboard) {
		this.dashboard = dashboard;
	}

	@GetMapping("/api/v1/me/dashboard")
	public DashboardResponse getDashboard(Authentication authentication) {
		return dashboard.getDashboard(authentication.getName(),
				RolePermissions.permissionsOf(authentication.getAuthorities()));
	}
}
