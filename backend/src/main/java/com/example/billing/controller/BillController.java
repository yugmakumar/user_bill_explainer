package com.example.billing.controller;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.userdetails.UserDetails;
import java.time.YearMonth;

import java.time.format.DateTimeParseException;
import java.util.NoSuchElementException;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import com.example.billing.model.Bill;
import com.example.billing.dto.BillSummary;
import com.example.billing.dto.LatestBills;
import org.springframework.web.bind.annotation.RequestParam;
import com.example.billing.model.TelecomPlan;
import com.example.billing.service.BillingService;
import com.example.billing.service.BillingService.GenerationResult;
import com.example.billing.service.ExplanationService;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;

@RestController
public class BillController {
	private final BillingService service;

	private final ExplanationService explanations;

	public BillController(BillingService service, ExplanationService explanations) {
		this.service = service;
		this.explanations = explanations;
	}

	@GetMapping("/api/v1/plans/{planId}")
	public ResponseEntity<TelecomPlan> getPlan(@PathVariable String planId) {
		return ResponseEntity.of(service.findPlan(planId));
	}

	@GetMapping("/api/v1/me/bills/latest")
	public LatestBills getLatestBills(@AuthenticationPrincipal UserDetails userDetails, @RequestParam(required = false) String planId) {
		return service.getLatestBills(userDetails.getUsername(), planId);
	}

	@GetMapping("/api/v1/me/bills/history")
	public BillSummary getBillHistory(@AuthenticationPrincipal UserDetails userDetails, @RequestParam(required = false) String before,
			@RequestParam(required = false) String planId, @RequestParam(defaultValue = "4") int count) {
		return service.getBillHistory(userDetails.getUsername(), before == null ? null : YearMonth.parse(before), planId, count);
	}

	@GetMapping("/api/v1/me/bills/{month}")
	public Bill getBill(@AuthenticationPrincipal UserDetails userDetails, @PathVariable String month,
			@RequestParam(required = false) String planId) {
		return service.getBill(userDetails.getUsername(), YearMonth.parse(month), planId);
	}

	@PostMapping("/api/v1/me/bills/{month}/explanation")
	public ResponseEntity<Void> explainBill(@AuthenticationPrincipal UserDetails userDetails, @PathVariable String month) {
		var bill = service.getBill(userDetails.getUsername(), YearMonth.parse(month));
		if (!"ISSUED".equals(bill.billStatus())) {
			throw new ResponseStatusException(HttpStatus.CONFLICT, "Issue the bill before requesting an explanation.");
		}
		explanations.explainIfMissing(bill);
		return ResponseEntity.noContent().build();
	}

	public record GenerateBillRequest(String userId, String planId) {}

	@PostMapping("/api/v1/bills/{month}/generate")
	public GenerationResult generateBill(@AuthenticationPrincipal UserDetails userDetails, @PathVariable String month,
			@RequestBody GenerateBillRequest request) {
		if (request.userId() == null || request.userId().isBlank()) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Select a user to generate a bill.");
		}
		if (request.planId() == null || request.planId().isBlank()) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Select a plan to generate a bill.");
		}
		return service.generateBill(userDetails.getUsername(), request.userId(), request.planId(), YearMonth.parse(month));
	}

	@ExceptionHandler(ResponseStatusException.class)
	ProblemDetail billingState(ResponseStatusException ex) {
		return ex.getBody();
	}

	@ExceptionHandler(DateTimeParseException.class)
	ProblemDetail invalidMonth() {
		return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "Use a billing month in YYYY-MM format.");
	}

	@ExceptionHandler(NoSuchElementException.class)
	ProblemDetail missingBill() {
		return ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, "No usage found for this user and month.");
	}
}
