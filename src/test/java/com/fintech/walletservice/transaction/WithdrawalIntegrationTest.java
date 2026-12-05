package com.fintech.walletservice.transaction;

import com.fintech.walletservice.AbstractIntegrationTest;
import com.fintech.walletservice.common.exception.InsufficientBalanceException;
import com.fintech.walletservice.idempotency.IdempotencyFacade.IdempotencyResult;
import com.fintech.walletservice.transaction.api.dto.*;
import com.fintech.walletservice.transaction.internal.AddMoneyService;
import com.fintech.walletservice.transaction.internal.GatewayWebhookService;
import com.fintech.walletservice.transaction.internal.TransactionStatus;
import com.fintech.walletservice.transaction.internal.TransferService;
import com.fintech.walletservice.transaction.internal.WithdrawalService;
import com.fintech.walletservice.user.api.dto.AuthResponse;
import com.fintech.walletservice.user.api.dto.RegisterRequest;
import com.fintech.walletservice.user.internal.AuthService;
import com.fintech.walletservice.wallet.api.dto.WalletResponse;
import com.fintech.walletservice.wallet.internal.WalletService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.math.BigDecimal;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
class WithdrawalIntegrationTest extends AbstractIntegrationTest {

	@Autowired
	private AuthService authService;

	@Autowired
	private AddMoneyService addMoneyService;

	@Autowired
	private WithdrawalService withdrawalService;

	@Autowired
	private TransferService transferService;

	@Autowired
	private GatewayWebhookService gatewayWebhookService;

	@Autowired
	private WalletService walletService;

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
				userId, new AddMoneyRequest(amount, "INR")
		);
		gatewayWebhookService.handleWebhook(
				new GatewayWebhookRequest(initiated.externalGatewayRef(), "SUCCESS", null)
		);
	}

	@Test
	void pendingWithdrawal_BlocksP2PTransferBeyondAvailableBalance_ThenSettlesCleanly() {
		AuthResponse alice = registerRandomUser("wd-alice");
		AuthResponse bob = registerRandomUser("wd-bob");
		fundWallet(alice.userId(), new BigDecimal("5000.00"));

		// 1. Initiate ₹4,000 withdrawal -> PENDING (balance=5000, blocked=4000, available=1000)
		IdempotencyResult<TransactionResponse> wdResult = withdrawalService.initiateWithdrawal(
				alice.userId(),
				"wd-key-" + UUID.randomUUID(),
				new WithdrawalRequest(new BigDecimal("4000.00"), "INR", "HDFC-0001")
		);

		assertEquals(202, wdResult.httpStatus());
		assertEquals(TransactionStatus.PENDING, wdResult.body().status());

		WalletResponse afterReserve = walletService.getUserWalletByCurrency(alice.userId(), "INR");
		assertEquals(0, new BigDecimal("5000.0000").compareTo(afterReserve.balance()));
		assertEquals(0, new BigDecimal("4000.0000").compareTo(afterReserve.blockedAmount()));
		assertEquals(0, new BigDecimal("1000.0000").compareTo(afterReserve.availableBalance()));

		// 2. Attempt ₹2,000 P2P transfer while ₹4,000 is reserved -> MUST fail
		assertThrows(InsufficientBalanceException.class, () ->
				transferService.transfer(
						alice.userId(),
						"p2p-key-" + UUID.randomUUID(),
						new TransferRequest(bob.email(), new BigDecimal("2000.00"), "INR")
				)
		);

		// 3. Settle withdrawal via webhook -> balance=1000, blocked=0, available=1000
		gatewayWebhookService.handleWebhook(
				new GatewayWebhookRequest(wdResult.body().externalGatewayRef(), "SUCCESS", null)
		);

		WalletResponse afterSettle = walletService.getUserWalletByCurrency(alice.userId(), "INR");
		assertEquals(0, new BigDecimal("1000.0000").compareTo(afterSettle.balance()));
		assertEquals(0, BigDecimal.ZERO.compareTo(afterSettle.blockedAmount()));
		assertEquals(0, new BigDecimal("1000.0000").compareTo(afterSettle.availableBalance()));
	}

	@Test
	void concurrentWithdrawalAndP2PTransfer_PreventOverSpending() throws Exception {
		AuthResponse alice = registerRandomUser("race-wd-alice");
		AuthResponse bob = registerRandomUser("race-wd-bob");
		fundWallet(alice.userId(), new BigDecimal("5000.00"));

		ExecutorService executor = Executors.newFixedThreadPool(2);
		CountDownLatch readyLatch = new CountDownLatch(2);
		CountDownLatch startLatch = new CountDownLatch(1);
		AtomicInteger successCount = new AtomicInteger(0);
		AtomicInteger insufficientCount = new AtomicInteger(0);

		Runnable withdrawalTask = () -> {
			readyLatch.countDown();
			try {
				startLatch.await();
				withdrawalService.initiateWithdrawal(
						alice.userId(),
						"race-wd-" + UUID.randomUUID(),
						new WithdrawalRequest(new BigDecimal("4000.00"), "INR", "ICICI-9999")
				);
				successCount.incrementAndGet();
			} catch (InsufficientBalanceException ex) {
				insufficientCount.incrementAndGet();
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
		};

		Runnable transferTask = () -> {
			readyLatch.countDown();
			try {
				startLatch.await();
				transferService.transfer(
						alice.userId(),
						"race-p2p-" + UUID.randomUUID(),
						new TransferRequest(bob.email(), new BigDecimal("2000.00"), "INR")
				);
				successCount.incrementAndGet();
			} catch (InsufficientBalanceException ex) {
				insufficientCount.incrementAndGet();
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
		};

		Future<?> f1 = executor.submit(withdrawalTask);
		Future<?> f2 = executor.submit(transferTask);
		assertTrue(readyLatch.await(5, TimeUnit.SECONDS));
		startLatch.countDown();
		f1.get(10, TimeUnit.SECONDS);
		f2.get(10, TimeUnit.SECONDS);
		executor.shutdown();

		assertEquals(1, successCount.get(), "Exactly one operation (withdrawal or transfer) must succeed");
		assertEquals(1, insufficientCount.get(), "The second operation must fail with InsufficientBalanceException");

		WalletResponse finalWallet = walletService.getUserWalletByCurrency(alice.userId(), "INR");
		assertTrue(finalWallet.availableBalance().compareTo(BigDecimal.ZERO) >= 0);
	}

	@Test
	void duplicateFailedWebhook_ReleasesReservedFundsOnlyOnce() {
		AuthResponse alice = registerRandomUser("dup-fail-alice");
		fundWallet(alice.userId(), new BigDecimal("5000.00"));

		IdempotencyResult<TransactionResponse> wdResult = withdrawalService.initiateWithdrawal(
				alice.userId(),
				"wd-fail-key-" + UUID.randomUUID(),
				new WithdrawalRequest(new BigDecimal("3000.00"), "INR", "SBI-5555")
		);

		GatewayWebhookRequest failedWebhook = new GatewayWebhookRequest(
				wdResult.body().externalGatewayRef(), "FAILED", "Beneficiary bank unreachable"
		);

		// First FAILED webhook releases ₹3,000
		gatewayWebhookService.handleWebhook(failedWebhook);
		// Second duplicate FAILED webhook must be a safe no-op
		gatewayWebhookService.handleWebhook(failedWebhook);

		WalletResponse finalWallet = walletService.getUserWalletByCurrency(alice.userId(), "INR");
		assertEquals(0, new BigDecimal("5000.0000").compareTo(finalWallet.balance()));
		assertEquals(0, BigDecimal.ZERO.compareTo(finalWallet.blockedAmount()));
		assertEquals(0, new BigDecimal("5000.0000").compareTo(finalWallet.availableBalance()));
	}
}