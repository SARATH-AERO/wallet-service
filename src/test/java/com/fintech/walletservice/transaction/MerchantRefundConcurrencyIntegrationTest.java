package com.fintech.walletservice.transaction;

import com.fintech.walletservice.AbstractIntegrationTest;
import com.fintech.walletservice.common.exception.RefundExceedsRemainingAmountException;
import com.fintech.walletservice.idempotency.IdempotencyFacade.IdempotencyResult;
import com.fintech.walletservice.merchant.api.dto.MerchantResponse;
import com.fintech.walletservice.merchant.api.dto.RegisterMerchantRequest;
import com.fintech.walletservice.merchant.internal.MerchantService;
import com.fintech.walletservice.transaction.api.dto.*;
import com.fintech.walletservice.transaction.internal.AddMoneyService;
import com.fintech.walletservice.transaction.internal.GatewayWebhookService;
import com.fintech.walletservice.transaction.internal.MerchantPaymentService;
import com.fintech.walletservice.user.api.dto.AuthResponse;
import com.fintech.walletservice.user.api.dto.RegisterRequest;
import com.fintech.walletservice.user.internal.AuthService;
import com.fintech.walletservice.wallet.internal.WalletService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
class MerchantRefundConcurrencyIntegrationTest extends AbstractIntegrationTest {

	@Autowired
	private AuthService authService;

	@Autowired
	private MerchantService merchantService;

	@Autowired
	private AddMoneyService addMoneyService;

	@Autowired
	private GatewayWebhookService gatewayWebhookService;

	@Autowired
	private MerchantPaymentService merchantPaymentService;

	@Autowired
	private WalletService walletService;

	@Autowired
	private JdbcTemplate jdbcTemplate;

	private String randomMobile(String seed) {
		return "9" + String.format("%09d", Math.abs(seed.hashCode()) % 1_000_000_000);
	}

	private AuthResponse registerCustomer() {
		String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 8);
		return authService.register(new RegisterRequest(
				"Customer " + suffix,
				"customer-" + suffix + "@example.com",
				randomMobile("c" + suffix),
				"StrongPass123"
		));
	}

	private MerchantResponse registerMerchant() {
		String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 8).toUpperCase();
		return merchantService.registerMerchant(new RegisterMerchantRequest(
				"MERCH_" + suffix,
				"Merchant Store " + suffix,
				"merchant-" + suffix.toLowerCase() + "@example.com",
				randomMobile("m" + suffix),
				"StrongPass123"
		));
	}

	private void fundCustomerWallet(Long userId, BigDecimal amount) {
		TransactionResponse initiated = addMoneyService.initiateAddMoney(
				userId, new AddMoneyRequest(amount, "INR")
		);
		gatewayWebhookService.handleWebhook(
				new GatewayWebhookRequest(initiated.externalGatewayRef(), "SUCCESS", null)
		);
	}

	@Test
	void concurrentPartialRefunds_SerializeOnParentRowLock_AndPreventOverRefund() throws Exception {
		AuthResponse customer = registerCustomer();
		MerchantResponse merchant = registerMerchant();
		fundCustomerWallet(customer.userId(), new BigDecimal("1000.00"));

		// 1. Customer pays Merchant ₹1,000.0000
		IdempotencyResult<TransactionResponse> paymentResult = merchantPaymentService.payMerchant(
				customer.userId(),
				"pay-key-" + UUID.randomUUID(),
				new MerchantPaymentRequest(merchant.merchantCode(), new BigDecimal("1000.00"), "INR")
		);
		assertEquals(201, paymentResult.httpStatus());
		assertEquals(merchant.merchantCode(), paymentResult.body().merchantCode());
		String paymentRef = paymentResult.body().referenceId();

		// 2. Merchant fires two concurrent ₹600 refund requests with different Idempotency-Keys
		ExecutorService executor = Executors.newFixedThreadPool(2);
		CountDownLatch readyLatch = new CountDownLatch(2);
		CountDownLatch startLatch = new CountDownLatch(1);
		AtomicInteger successCount = new AtomicInteger(0);
		AtomicInteger rejected422Count = new AtomicInteger(0);

		Callable<Void> refundTask1 = () -> {
			readyLatch.countDown();
			startLatch.await();
			try {
				merchantPaymentService.refundMerchantPayment(
						merchant.userId(),
						false,
						paymentRef,
						"refund-key-1-" + UUID.randomUUID(),
						new RefundRequest(new BigDecimal("600.00"), "Partial refund 1")
				);
				successCount.incrementAndGet();
			} catch (RefundExceedsRemainingAmountException ex) {
				rejected422Count.incrementAndGet();
			}
			return null;
		};

		Callable<Void> refundTask2 = () -> {
			readyLatch.countDown();
			startLatch.await();
			try {
				merchantPaymentService.refundMerchantPayment(
						merchant.userId(),
						false,
						paymentRef,
						"refund-key-2-" + UUID.randomUUID(),
						new RefundRequest(new BigDecimal("600.00"), "Partial refund 2")
				);
				successCount.incrementAndGet();
			} catch (RefundExceedsRemainingAmountException ex) {
				rejected422Count.incrementAndGet();
			}
			return null;
		};

		Future<Void> f1 = executor.submit(refundTask1);
		Future<Void> f2 = executor.submit(refundTask2);
		assertTrue(readyLatch.await(5, TimeUnit.SECONDS));
		startLatch.countDown();
		f1.get(10, TimeUnit.SECONDS);
		f2.get(10, TimeUnit.SECONDS);
		executor.shutdown();

		// 3. Assert 1 succeeded, 1 failed with 422
		assertEquals(1, successCount.get(), "Exactly one ₹600 refund must succeed");
		assertEquals(1, rejected422Count.get(), "Second ₹600 refund must fail with 422 RefundExceedsRemainingAmountException");

		// 4. Verify original.refundedAmount == 600.0000 and child REFUND count == 1
		TransactionResponse refreshedPayment = addMoneyService.getTransactionStatus(customer.userId(), paymentRef);
		assertEquals(0, new BigDecimal("600.0000").compareTo(refreshedPayment.refundedAmount()));

		Long parentId = jdbcTemplate.queryForObject(
				"SELECT id FROM transactions WHERE reference_id = ?", Long.class, paymentRef
		);
		Integer childRefundCount = jdbcTemplate.queryForObject(
				"SELECT COUNT(*) FROM transactions WHERE parent_transaction_id = ? AND type = 'REFUND'",
				Integer.class, parentId
		);
		assertEquals(1, childRefundCount);

		// 5. Verify Merchant & Customer wallet balances match to the paisa
		BigDecimal customerFinal = walletService.getUserWalletByCurrency(customer.userId(), "INR").balance();
		BigDecimal merchantFinal = walletService.getUserWalletByCurrency(merchant.userId(), "INR").balance();
		assertEquals(0, new BigDecimal("600.0000").compareTo(customerFinal));
		assertEquals(0, new BigDecimal("400.0000").compareTo(merchantFinal));

		// 6. Verify double-entry ledger entries for the child REFUND match wallet balances
		record LedgerRow(Long walletId, String entryType, BigDecimal amount, BigDecimal balanceAfter) {}

		var refundLedgerRows = jdbcTemplate.query("""
				SELECT le.wallet_id, le.entry_type, le.amount, le.balance_after
				FROM ledger_entries le
				JOIN transactions t ON le.transaction_id = t.id
				WHERE t.parent_transaction_id = ? AND t.type = 'REFUND'
				ORDER BY le.entry_type
				""",
				(rs, rowNum) -> new LedgerRow(
						rs.getLong("wallet_id"),
						rs.getString("entry_type"),
						rs.getBigDecimal("amount"),
						rs.getBigDecimal("balance_after")
				),
				parentId);

		assertEquals(2, refundLedgerRows.size(), "Refund must produce exactly 1 CREDIT and 1 DEBIT ledger entry");
		// Ordered ASC by entry_type -> index 0 is CREDIT (customer), index 1 is DEBIT (merchant)
		assertEquals("CREDIT", refundLedgerRows.get(0).entryType());
		assertEquals(0, new BigDecimal("600.0000").compareTo(refundLedgerRows.get(0).amount()));
		assertEquals(0, new BigDecimal("600.0000").compareTo(refundLedgerRows.get(0).balanceAfter()));

		assertEquals("DEBIT", refundLedgerRows.get(1).entryType());
		assertEquals(0, new BigDecimal("600.0000").compareTo(refundLedgerRows.get(1).amount()));
		assertEquals(0, new BigDecimal("400.0000").compareTo(refundLedgerRows.get(1).balanceAfter()));
	}
}