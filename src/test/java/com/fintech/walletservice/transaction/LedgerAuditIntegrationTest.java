package com.fintech.walletservice.transaction;

import com.fintech.walletservice.AbstractIntegrationTest;
import com.fintech.walletservice.idempotency.IdempotencyFacade.IdempotencyResult;
import com.fintech.walletservice.merchant.api.dto.MerchantResponse;
import com.fintech.walletservice.merchant.api.dto.RegisterMerchantRequest;
import com.fintech.walletservice.merchant.internal.MerchantService;
import com.fintech.walletservice.transaction.api.dto.*;
import com.fintech.walletservice.transaction.internal.*;
import com.fintech.walletservice.user.api.dto.AuthResponse;
import com.fintech.walletservice.user.api.dto.RegisterRequest;
import com.fintech.walletservice.user.internal.AuthService;
import com.fintech.walletservice.wallet.internal.WalletService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest
class LedgerAuditIntegrationTest extends AbstractIntegrationTest {

	private static final long SYSTEM_ESCROW_WALLET_ID = 1L;
	private static final BigDecimal INITIAL_ESCROW_SEED = new BigDecimal("999999999999.0000");

	@Autowired
	private AuthService authService;

	@Autowired
	private MerchantService merchantService;

	@Autowired
	private AddMoneyService addMoneyService;

	@Autowired
	private GatewayWebhookService gatewayWebhookService;

	@Autowired
	private TransferService transferService;

	@Autowired
	private WithdrawalService withdrawalService;

	@Autowired
	private MerchantPaymentService merchantPaymentService;

	@Autowired
	private WalletService walletService;

	@Autowired
	private JdbcTemplate jdbcTemplate;

	private String randomMobile(String seed) {
		return "9" + String.format("%09d", Math.abs(seed.hashCode()) % 1_000_000_000);
	}

	private AuthResponse registerUser(String prefix) {
		String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 8);
		return authService.register(new RegisterRequest(
				prefix + " User",
				prefix + "-" + suffix + "@example.com",
				randomMobile(prefix + suffix),
				"StrongPass123"
		));
	}

	private MerchantResponse registerMerchant( ) {
		String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 8).toUpperCase();
		return merchantService.registerMerchant(new RegisterMerchantRequest(
				"AUDIT_MERCH" + "_" + suffix,
				"AUDIT_MERCH" + " Store",
				"AUDIT_MERCH".toLowerCase() + "-" + suffix.toLowerCase() + "@example.com",
				randomMobile("m" + suffix),
				"StrongPass123"
		));
	}

	private void addMoneyAndSettle(Long userId, String amount) {
		TransactionResponse initiated = addMoneyService.initiateAddMoney(
				userId,
				"add-" + UUID.randomUUID(),
				new AddMoneyRequest(new BigDecimal(amount), "INR")
		).body();
		gatewayWebhookService.handleWebhook(
				new GatewayWebhookRequest(initiated.externalGatewayRef(), "SUCCESS", null)
		);
	}

	@Test
	void fullMixedOperations_PreservePerWalletAndGlobalDoubleEntryInvariants() {
		// 1. Onboard actors: Alice, Bob, Charlie, and Merchant (Swiggy)
		AuthResponse alice = registerUser("audit-alice");
		AuthResponse bob = registerUser("audit-bob");
		AuthResponse charlie = registerUser("audit-charlie");
		MerchantResponse merchant = registerMerchant( );

		// 2. ADD_MONEY: Fund Alice (₹10,000.00) and Bob (₹4,000.00)
		addMoneyAndSettle(alice.userId(), "10000.00");
		addMoneyAndSettle(bob.userId(), "4000.00");

		// 3. P2P_TRANSFER #1 (Settled): Alice -> Bob ₹2,500.00
		transferService.transfer(
				alice.userId(),
				"p2p-1-" + UUID.randomUUID(),
				new TransferRequest(bob.email(), new BigDecimal("2500.00"), "INR")
		);

		// 4. P2P_TRANSFER #2 (To be Reversed): Bob -> Charlie ₹1,200.00
		IdempotencyResult<TransactionResponse> p2pToReverse = transferService.transfer(
				bob.userId(),
				"p2p-2-" + UUID.randomUUID(),
				new TransferRequest(charlie.email(), new BigDecimal("1200.00"), "INR")
		);

		// 5. REVERSAL: Admin reverses Bob -> Charlie ₹1,200.00
		merchantPaymentService.reverseP2PTransfer(
				1L,
				p2pToReverse.body().referenceId(),
				"rev-" + UUID.randomUUID(),
				new ReversalRequest("Audit reversal test")
		);

		// 6. MERCHANT_PAYMENT: Alice pays Merchant ₹3,000.00
		IdempotencyResult<TransactionResponse> merchantPay = merchantPaymentService.payMerchant(
				alice.userId(),
				"mpay-" + UUID.randomUUID(),
				new MerchantPaymentRequest(merchant.merchantCode(), new BigDecimal("3000.00"), "INR")
		);

		// 7. PARTIAL REFUNDS: Merchant refunds ₹750.00 and ₹250.00 (₹1,000.00 total)
		merchantPaymentService.refundMerchantPayment(
				merchant.userId(),
				false,
				merchantPay.body().referenceId(),
				"ref-1-" + UUID.randomUUID(),
				new RefundRequest(new BigDecimal("750.00"), "Partial item return 1")
		);
		merchantPaymentService.refundMerchantPayment(
				merchant.userId(),
				false,
				merchantPay.body().referenceId(),
				"ref-2-" + UUID.randomUUID(),
				new RefundRequest(new BigDecimal("250.00"), "Partial item return 2")
		);

		// 8. WITHDRAWAL #1 (Settled): Alice withdraws ₹1,500.00 -> SUCCESS
		IdempotencyResult<TransactionResponse> wdSuccess = withdrawalService.initiateWithdrawal(
				alice.userId(),
				"wd-ok-" + UUID.randomUUID(),
				new WithdrawalRequest(new BigDecimal("1500.00"), "INR", "HDFC-1122")
		);
		gatewayWebhookService.handleWebhook(
				new GatewayWebhookRequest(wdSuccess.body().externalGatewayRef(), "SUCCESS", null)
		);

		// 9. WITHDRAWAL #2 (Failed): Bob attempts ₹500.00 withdrawal -> FAILED (releases reserve, no ledger entry)
		IdempotencyResult<TransactionResponse> wdFailed = withdrawalService.initiateWithdrawal(
				bob.userId(),
				"wd-fail-" + UUID.randomUUID(),
				new WithdrawalRequest(new BigDecimal("500.00"), "INR", "ICICI-3344")
		);
		gatewayWebhookService.handleWebhook(
				new GatewayWebhookRequest(wdFailed.body().externalGatewayRef(), "FAILED", "Bank timeout")
		);

		// Sanity-check exact expected ending balances for our 4 test actors:
		// Alice: +10000 - 2500 - 3000 + 750 + 250 - 1500 = 4000.0000
		// Bob:   +4000 + 2500 - 1200 + 1200 = 6500.0000
		// Charlie: +1200 - 1200 = 0.0000
		// Merchant: +3000 - 750 - 250 = 2000.0000
		assertEquals(0, new BigDecimal("4000.0000").compareTo(
				walletService.getUserWalletByCurrency(alice.userId(), "INR").balance()));
		assertEquals(0, new BigDecimal("6500.0000").compareTo(
				walletService.getUserWalletByCurrency(bob.userId(), "INR").balance()));
		assertEquals(0, BigDecimal.ZERO.compareTo(
				walletService.getUserWalletByCurrency(charlie.userId(), "INR").balance()));
		assertEquals(0, new BigDecimal("2000.0000").compareTo(
				walletService.getUserWalletByCurrency(merchant.userId(), "INR").balance()));

		// =========================================================================
		// INVARIANT 1: For EVERY wallet in DB,
		// InitialSeed + SUM(CREDIT) - SUM(DEBIT) == wallet.balance
		// =========================================================================
		record WalletAuditRow(
				Long walletId,
				BigDecimal actualBalance,
				BigDecimal totalCredits,
				BigDecimal totalDebits
		) {}

		List<WalletAuditRow> walletRows = jdbcTemplate.query("""
				SELECT
				    w.id AS wallet_id,
				    w.balance AS actual_balance,
				    COALESCE(SUM(IF(le.entry_type = 'CREDIT', le.amount, 0)), 0.0000) AS total_credits,
				    COALESCE(SUM(IF(le.entry_type = 'DEBIT', le.amount, 0)), 0.0000) AS total_debits
				FROM wallets w
				LEFT JOIN ledger_entries le ON w.id = le.wallet_id
				GROUP BY w.id, w.balance
				""",
				(rs, rowNum) -> new WalletAuditRow(
						rs.getLong("wallet_id"),
						rs.getBigDecimal("actual_balance"),
						rs.getBigDecimal("total_credits"),
						rs.getBigDecimal("total_debits")
				)
		);

		assertTrue(walletRows.size() >= 5, "Expected at least escrow + 4 test wallets");

		for (WalletAuditRow row : walletRows) {
			BigDecimal initialSeed = (row.walletId() == SYSTEM_ESCROW_WALLET_ID)
					? INITIAL_ESCROW_SEED
					: BigDecimal.ZERO;

			BigDecimal expectedBalance = initialSeed
					.add(row.totalCredits())
					.subtract(row.totalDebits());

			assertEquals(
					0,
					expectedBalance.compareTo(row.actualBalance()),
					() -> "Ledger mismatch on walletId=" + row.walletId()
							+ ": expected=" + expectedBalance + ", actual=" + row.actualBalance()
			);
		}

		// =========================================================================
		// INVARIANT 2: Across the ENTIRE ledger_entries table,
		// SUM(CREDIT) == SUM(DEBIT)
		// =========================================================================
		BigDecimal globalCredits = jdbcTemplate.queryForObject(
				"SELECT COALESCE(SUM(amount), 0.0000) FROM ledger_entries WHERE entry_type = 'CREDIT'",
				BigDecimal.class
		);
		BigDecimal globalDebits = jdbcTemplate.queryForObject(
				"SELECT COALESCE(SUM(amount), 0.0000) FROM ledger_entries WHERE entry_type = 'DEBIT'",
				BigDecimal.class
		);

		assert globalCredits != null;
		assertTrue(globalCredits.compareTo(BigDecimal.ZERO) > 0, "Global ledger credits must be positive");
		assertEquals(
				0,
				globalCredits.compareTo(globalDebits),
				() -> "Global double-entry imbalance! SUM(CREDIT)=" + globalCredits + ", SUM(DEBIT)=" + globalDebits
		);
	}
}