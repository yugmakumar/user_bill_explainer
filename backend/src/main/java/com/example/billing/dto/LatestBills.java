package com.example.billing.dto;

import com.example.billing.model.Bill;

public record LatestBills(Bill latestBill, Bill previousBill) {}
