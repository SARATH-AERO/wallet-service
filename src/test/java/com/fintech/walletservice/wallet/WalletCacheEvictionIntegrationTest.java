package com.fintech.walletservice.wallet;

import com.fintech.walletservice.AbstractIntegrationTest;
import com.fintech.walletservice.common.cache.RedisCacheConfig;
import com.fintech.walletservice.common.exception.InsufficientBalanceException;
import com.fintech.walletservice.transaction.api.dto.AddMoneyRequest;
import com.fintech.walletservice.transaction.api.dto.GatewayWebhookRequest;
import com.fintech.walletservice.transaction.api.dto.TransactionResponse;
import com.fintech.walletservice.transaction.api.dto.TransferRequest;
import com.fintech.walletservice.transaction.internal.AddMoneyService;
import com.fintech.walletservice.transaction.internal.GatewayWebhookService;
import com.fintech.walletservice.transaction.internal.TransferService;
import com.fintech.walletservice.user.api.dto.AuthResponse;
import com.fintech.walletservice.user.api.dto.RegisterRequest;
import com.fintech.walletservice.user.internal.AuthService;
import com.fintech.walletservice.wallet.api.dto.WalletResponse;
import com.fintech.walletservice.wallet.internal.WalletService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.util.Objects;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
class WalletCacheEvictionIntegrationTest extends AbstractIntegrationTest {

	@Autowired
	private AuthService authService;

	@Autowired
	private AddMoneyService addMoneyService;

	@Autowired
	private GatewayWebhookService gatewayWebhookService;

	@Autowired
	private TransferService transferService;

	@Autowired
	private WalletService walletService;

	@Autowired
	private WalletFacade walletFacade;

	@Autowired
	private CacheManager cacheManager;

	@Autowired
	private TransactionTemplate transactionTemplate;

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

	private void fundWallet(Long userId, BigDecimal amount) {
		TransactionResponse initiated = addMoneyService.initiateAddMoney(
				userId,
				"fund-" + UUID.randomUUID(),
				new AddMoneyRequest(amount, "INR")
		).body();
		gatewayWebhookService.handleWebhook(
				new GatewayWebhookRequest(initiated.externalGatewayRef(), "SUCCESS", null)
		);
	}

	@Test
	void rolledBackTransfer_DoesNotEvictRedisCache_WhileCommittedTransfer_EvictsBothSenderAndReceiver() {
		AuthResponse sender = registerRandomUser("cache-sender");
		AuthResponse receiver = registerRandomUser("cache-receiver");
		fundWallet(sender.userId(), new BigDecimal("2000.00"));

		Cache userWalletsCache = Objects.requireNonNull(cacheManager.getCache(RedisCacheConfig.USER_WALLETS_CACHE));
		Cache currencyCache = Objects.requireNonNull(cacheManager.getCache(RedisCacheConfig.USER_WALLET_CURRENCY_CACHE));

		// 1. Prime Redis cache for both sender and receiver
		walletService.getUserWallets(sender.userId());
		walletService.getUserWalletByCurrency(sender.userId(), "INR");
		walletService.getUserWallets(receiver.userId());
		walletService.getUserWalletByCurrency(receiver.userId(), "INR");

		assertNotNull(userWalletsCache.get(sender.userId()));
		assertNotNull(currencyCache.get(sender.userId() + ":INR"));
		assertNotNull(userWalletsCache.get(receiver.userId()));
		assertNotNull(currencyCache.get(receiver.userId() + ":INR"));

		// 2A. Rolled-back transfer due to insufficient funds must NOT evict cache
		assertThrows(InsufficientBalanceException.class, () ->
				transferService.transfer(
						sender.userId(),
						"fail-tx-" + UUID.randomUUID(),
						new TransferRequest(receiver.email(), new BigDecimal("5000.00"), "INR")
				)
		);

		assertNotNull(userWalletsCache.get(sender.userId()), "Sender list cache must survive failed transfer");
		assertNotNull(currencyCache.get(sender.userId() + ":INR"), "Sender currency cache must survive failed transfer");
		assertNotNull(userWalletsCache.get(receiver.userId()), "Receiver list cache must survive failed transfer");
		assertNotNull(currencyCache.get(receiver.userId() + ":INR"), "Receiver currency cache must survive failed transfer");

		// 2B. Mid-transaction rollback AFTER WalletBalanceChangedEvent is published must NOT evict cache
		assertThrows(IllegalStateException.class, () ->
				transactionTemplate.executeWithoutResult(status -> {
					walletFacade.executeAtomicTransfer(
							sender.userId(), receiver.userId(), "INR", new BigDecimal("500.00")
					);
					throw new IllegalStateException("Simulated failure after debit/credit before commit");
				})
		);

		assertNotNull(userWalletsCache.get(sender.userId()), "AFTER_COMMIT must not evict on rollback");
		assertNotNull(currencyCache.get(sender.userId() + ":INR"), "AFTER_COMMIT must not evict on rollback");
		assertNotNull(userWalletsCache.get(receiver.userId()), "AFTER_COMMIT must not evict on rollback");
		assertNotNull(currencyCache.get(receiver.userId() + ":INR"), "AFTER_COMMIT must not evict on rollback");

		// 3. Committed P2P transfer MUST evict both sender and receiver cache entries
		transferService.transfer(
				sender.userId(),
				"ok-tx-" + UUID.randomUUID(),
				new TransferRequest(receiver.email(), new BigDecimal("500.00"), "INR")
		);

		assertNull(userWalletsCache.get(sender.userId()), "Sender list cache must be evicted after commit");
		assertNull(currencyCache.get(sender.userId() + ":INR"), "Sender currency cache must be evicted after commit");
		assertNull(userWalletsCache.get(receiver.userId()), "Receiver list cache must be evicted after commit");
		assertNull(currencyCache.get(receiver.userId() + ":INR"), "Receiver currency cache must be evicted after commit");

		// 4. Subsequent reads return updated balances and repopulate Redis
		WalletResponse updatedSender = walletService.getUserWalletByCurrency(sender.userId(), "INR");
		WalletResponse updatedReceiver = walletService.getUserWalletByCurrency(receiver.userId(), "INR");
		assertEquals(0, new BigDecimal("1500.0000").compareTo(updatedSender.balance()));
		assertEquals(0, new BigDecimal("500.0000").compareTo(updatedReceiver.balance()));
	}
}