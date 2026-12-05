package com.fintech.walletservice.transaction;

import com.fintech.walletservice.AbstractIntegrationTest;
import com.fintech.walletservice.common.cache.RedisCacheConfig;
import com.fintech.walletservice.common.observability.WalletMetrics;
import com.fintech.walletservice.transaction.api.dto.AddMoneyRequest;
import com.fintech.walletservice.transaction.api.dto.GatewayWebhookRequest;
import com.fintech.walletservice.transaction.api.dto.TransactionResponse;
import com.fintech.walletservice.transaction.internal.AddMoneyService;
import com.fintech.walletservice.transaction.internal.GatewayWebhookService;
import com.fintech.walletservice.transaction.internal.SimulatedPaymentGatewayClient;
import com.fintech.walletservice.transaction.internal.SimulatedPaymentGatewayClient.GatewayTransactionStatus;
import com.fintech.walletservice.transaction.internal.TransactionReconciliationJob;
import com.fintech.walletservice.transaction.internal.TransactionStatus;
import com.fintech.walletservice.user.api.dto.AuthResponse;
import com.fintech.walletservice.user.api.dto.RegisterRequest;
import com.fintech.walletservice.user.internal.AuthService;
import com.fintech.walletservice.wallet.api.dto.WalletResponse;
import com.fintech.walletservice.wallet.internal.WalletService;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@TestPropertySource(properties = {
		"app.reconciliation.initial-delay-ms=3600000",
		"app.reconciliation.fixed-delay-ms=3600000",
		"app.idempotency.cleanup-initial-delay-ms=3600000"
})
class ReconciliationIntegrationTest extends AbstractIntegrationTest {

	@Autowired
	private AuthService authService;

	@Autowired
	private AddMoneyService addMoneyService;

	@Autowired
	private GatewayWebhookService gatewayWebhookService;

	@Autowired
	private TransactionReconciliationJob reconciliationJob;

	@Autowired
	private SimulatedPaymentGatewayClient gatewayClient;

	@Autowired
	private WalletService walletService;

	@Autowired
	private CacheManager cacheManager;

	@Autowired
	private JdbcTemplate jdbcTemplate;

	@Autowired
	private MeterRegistry meterRegistry;

	@BeforeEach
	void setUp() {
		//noinspection SqlResolve
		jdbcTemplate.update("DELETE FROM shedlock");
		gatewayClient.clearStubs();
	}

	@AfterEach
	void tearDown() {
		gatewayClient.clearStubs();
	}

	private AuthResponse registerRandomUser(String prefix) {
		String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 8);
		String mobile = "9" + String.format("%09d", Math.abs(suffix.hashCode()) % 1_000_000_000);
		return authService.register(new RegisterRequest(
				prefix + " User",
				prefix + "-" + suffix + "@example.com",
				mobile,
				"StrongPass123"
		));
	}

	private void backdateTransaction(String referenceId, Instant updatedAt) {
		jdbcTemplate.update(
				"UPDATE transactions SET updated_at = ? WHERE reference_id = ?",
				LocalDateTime.ofInstant(updatedAt, ZoneOffset.UTC),
				referenceId
		);
	}

	private void evictWalletCache(Long userId, String currency) {
		Cache listCache = cacheManager.getCache(RedisCacheConfig.USER_WALLETS_CACHE);
		if (listCache != null) {
			listCache.evict(userId);
		}
		Cache currencyCache = cacheManager.getCache(RedisCacheConfig.USER_WALLET_CURRENCY_CACHE);
		if (currencyCache != null) {
			currencyCache.evict(userId + ":" + currency);
		}
	}

	@Test
	void scenarioC_ReconcileStuckPendingAddMoney_AndNotFoundInitiatedWithdrawal() {
		AuthResponse alice = registerRandomUser("recon-alice");

		// 0. Fund Alice with a settled ₹2,000 opening balance so balance >= blocked_amount holds
		TransactionResponse initialFunding = addMoneyService.initiateAddMoney(
				alice.userId(),
				"init-fund-" + UUID.randomUUID(),
				new AddMoneyRequest(new BigDecimal("2000.00"), "INR")
		).body();
		gatewayWebhookService.handleWebhook(
				new GatewayWebhookRequest(initialFunding.externalGatewayRef(), "SUCCESS", null)
		);

		double recoveredBefore = meterRegistry.counter(WalletMetrics.METRIC_RECONCILIATION_RECOVERED).count();
		LocalDateTime stuckUtc = LocalDateTime.ofInstant(
				Instant.now().minus(5, ChronoUnit.MINUTES), ZoneOffset.UTC
		);

		// 1. Seed a stuck PENDING Add-Money transaction (₹2,500) -> Gateway reports SUCCESS
		TransactionResponse stuckAddMoney = addMoneyService.initiateAddMoney(
				alice.userId(),
				"add-stuck-" + UUID.randomUUID(),
				new AddMoneyRequest(new BigDecimal("2500.00"), "INR")
		).body();
		assertEquals(TransactionStatus.PENDING, stuckAddMoney.status());
		String addMoneyRef = stuckAddMoney.referenceId();
		String addMoneyGwRef = stuckAddMoney.externalGatewayRef();

		backdateTransaction(addMoneyRef, Instant.now().minus(5, ChronoUnit.MINUTES));
		gatewayClient.stubTransactionStatus(addMoneyRef, GatewayTransactionStatus.SUCCESS, addMoneyGwRef, null);

		// 2. Seed a stuck INITIATED Withdrawal (₹1,500) with blocked_amount > 0 -> Gateway reports NOT_FOUND
		Long userWalletId = walletService.getUserWalletByCurrency(alice.userId(), "INR").walletId();
		String stuckWdRef = "TXN_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16).toUpperCase();

		jdbcTemplate.update("UPDATE wallets SET blocked_amount = 1500.0000 WHERE id = ?", userWalletId);
		jdbcTemplate.update("""
				INSERT INTO transactions (
				    reference_id, initiated_by_user_id, idempotency_key, type,
				    source_wallet_id, destination_wallet_id, amount, currency,
				    bank_account_ref, status, created_at, updated_at
				) VALUES (?, ?, ?, 'WITHDRAWAL', ?, 1, 1500.0000, 'INR', 'HDFC-7788', 'INITIATED', ?, ?)
				""",
				stuckWdRef,
				alice.userId(),
				"wd-stuck-" + UUID.randomUUID(),
				userWalletId,
				stuckUtc,
				stuckUtc
		);

		// Evict cache after raw SQL update so pre-reconciliation read reflects balance=2000, blocked=1500
		evictWalletCache(alice.userId(), "INR");
		WalletResponse beforeRecon = walletService.getUserWalletByCurrency(alice.userId(), "INR");
		assertEquals(0, new BigDecimal("2000.0000").compareTo(beforeRecon.balance()));
		assertEquals(0, new BigDecimal("1500.0000").compareTo(beforeRecon.blockedAmount()));
		assertEquals(0, new BigDecimal("500.0000").compareTo(beforeRecon.availableBalance()));

		gatewayClient.stubTransactionStatus(stuckWdRef, GatewayTransactionStatus.NOT_FOUND, null, null);

		// 3. Run reconciliation job once to recover both stuck transactions
		reconciliationJob.reconcileStuckTransactions();

		// 4. Verify Add-Money settled to SUCCESS with 2 balanced ledger entries
		TransactionResponse settledAddMoney = addMoneyService.getTransactionStatus(alice.userId(), addMoneyRef);
		assertEquals(TransactionStatus.SUCCESS, settledAddMoney.status());

		Long addTxnId = jdbcTemplate.queryForObject(
				"SELECT id FROM transactions WHERE reference_id = ?", Long.class, addMoneyRef
		);
		Integer ledgerCount = jdbcTemplate.queryForObject(
				"SELECT COUNT(*) FROM ledger_entries WHERE transaction_id = ?", Integer.class, addTxnId
		);
		assertEquals(2, ledgerCount, "Add-Money settlement must create exactly 2 balanced ledger entries");

		// Subsequent duplicate SUCCESS webhook must be a safe no-op
		gatewayWebhookService.handleWebhook(new GatewayWebhookRequest(addMoneyGwRef, "SUCCESS", null));
		Integer ledgerCountAfterWebhook = jdbcTemplate.queryForObject(
				"SELECT COUNT(*) FROM ledger_entries WHERE transaction_id = ?", Integer.class, addTxnId
		);
		assertEquals(2, ledgerCountAfterWebhook);

		// 5. Verify NOT_FOUND Withdrawal transitioned to FAILED and released blocked_amount to 0
		TransactionResponse failedWithdrawal = addMoneyService.getTransactionStatus(alice.userId(), stuckWdRef);
		assertEquals(TransactionStatus.FAILED, failedWithdrawal.status());

		// Final balance = 2000 (initial) + 2500 (reconciled add-money) = 4500.0000; blocked = 0.0000
		WalletResponse afterRecon = walletService.getUserWalletByCurrency(alice.userId(), "INR");
		assertEquals(0, new BigDecimal("4500.0000").compareTo(afterRecon.balance()));
		assertEquals(0, BigDecimal.ZERO.compareTo(afterRecon.blockedAmount()));
		assertEquals(0, new BigDecimal("4500.0000").compareTo(afterRecon.availableBalance()));

		double recoveredAfter = meterRegistry.counter(WalletMetrics.METRIC_RECONCILIATION_RECOVERED).count();
		assertTrue(recoveredAfter >= recoveredBefore + 2.0, "Reconciliation metric must record both recovered transactions");
	}
}