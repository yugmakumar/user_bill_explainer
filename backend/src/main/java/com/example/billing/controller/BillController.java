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
import com.example.billing.dto.BillHistoryPage;
import com.example.billing.dto.LatestBills;
import org.springframework.web.bind.annotation.RequestParam;
import com.example.billing.model.TelecomPlan;
import com.example.billing.service.BillingService;
import com.example.billing.service.BillingService.GenerationResult;
import com.example.billing.service.ExplanationService;
import org.springframework.web.bind.annotation.PostMapping;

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
	public LatestBills getLatestBills(@AuthenticationPrincipal UserDetails userDetails) {
		return service.getLatestBills(userDetails.getUsername());
	}

	@GetMapping("/api/v1/me/bills/history")
	public BillHistoryPage getBillHistory(@AuthenticationPrincipal UserDetails userDetails, @RequestParam(required = false) String before) {
		return service.getBillHistory(userDetails.getUsername(), before == null ? null : YearMonth.parse(before));
	}

	@GetMapping("/api/v1/me/bills/{month}")
	public Bill getBill(@AuthenticationPrincipal UserDetails userDetails, @PathVariable String month) {
		return service.getBill(userDetails.getUsername(), YearMonth.parse(month));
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

	@PostMapping("/api/v1/me/bills/{month}/generate")
	public GenerationResult generateBill(@AuthenticationPrincipal UserDetails userDetails, @PathVariable String month) {
		return service.generateBill(userDetails.getUsername(), YearMonth.parse(month));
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
