package com.example.billing.repository;

import com.example.billing.dto.BillSummary;
import com.example.billing.model.Bill;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Collectors;
import tools.jackson.databind.ObjectMapper;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;

public class IssuedBillFixture {
	public static List<Bill> sampleBills(ObjectMapper mapper) {
		try (var input = IssuedBillFixture.class.getResourceAsStream("/fixtures/issued-bills.json")) {
			return List.of(mapper.readValue(input, Bill[].class));
		} catch (IOException ex) {
			throw new UncheckedIOException(ex);
		}
	}

	/** Backs the repository's bill lookups and saves with an in-memory list, which the test can change. */
	public static List<Bill> stubBillStore(BillingRepository repository, List<Bill> initial) {
		var bills = new ArrayList<>(initial);
		doAnswer(call -> {
			String userId = call.getArgument(0);
			YearMonth month = call.getArgument(1);
			String planId = call.getArgument(2);
			return bills.stream()
					.filter(bill -> bill.userId().equals(userId) && bill.billingMonth().equals(month.toString()))
					.filter(bill -> planId == null || planId.equals(bill.planId()) && "ISSUED".equals(bill.billStatus()))
					.max(Comparator.comparingInt(Bill::revision));
		}).when(repository).findIssuedBill(anyString(), any(YearMonth.class), any());
		doAnswer(call -> {
			String userId = call.getArgument(0);
			YearMonth before = call.getArgument(1);
			int n = call.getArgument(2);
			String planId = call.getArgument(3);
			boolean includeNext = call.getArgument(4);
			return bills.stream()
					.filter(bill -> bill.userId().equals(userId))
					.filter(bill -> planId == null || planId.equals(bill.planId()) && "ISSUED".equals(bill.billStatus()))
					.filter(bill -> before == null || YearMonth.parse(bill.billingMonth()).isBefore(before))
					.collect(Collectors.toMap(Bill::billingMonth, bill -> bill,
							(a, b) -> a.revision() >= b.revision() ? a : b))
					.values().stream().sorted(Comparator.comparing(Bill::billingMonth).reversed())
					.limit(includeNext ? n + 1 : n).toList();
		}).when(repository).getBillsNewestFirst(anyString(), any(), anyInt(), any(), anyBoolean());
		doAnswer(call -> repository.getBillsNewestFirst(call.getArgument(0), call.getArgument(1), call.getArgument(2),
				call.getArgument(3), call.getArgument(4)).stream()
				.map(b -> new BillSummary.Entry(b.billId(), b.billingMonth(), b.cycleStart(), b.totalAmount(), b.currency(), b.breakdown()))
				.toList()
		).when(repository).getBillSummariesNewestFirst(anyString(), any(), anyInt(), any(), anyBoolean());
		doAnswer(call -> {
			Bill bill = call.getArgument(0);
			bills.add(bill);
			return bill;
		}).when(repository).appendRevision(any(Bill.class));
		return bills;
	}
}
