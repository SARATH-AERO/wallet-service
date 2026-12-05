package com.fintech.walletservice.transaction;

import com.fintech.walletservice.AbstractIntegrationTest;
import com.fintech.walletservice.common.exception.IdempotencyConflictException;
import com.fintech.walletservice.common.exception.IdempotencyInProgressException;
import com.fintech.walletservice.common.exception.InsufficientBalanceException;
import com.fintech.walletservice.idempotency.IdempotencyFacade.IdempotencyResult;
import com.fintech.walletservice.transaction.api.dto.AddMoneyRequest;
import com.fintech.walletservice.transaction.api.dto.GatewayWebhookRequest;
import com.fintech.walletservice.transaction.api.dto.TransactionResponse;
import com.fintech.walletservice.transaction.api.dto.TransferRequest;
import com.fintech.walletservice.transaction.internal.AddMoneyService;
import com.fintech.walletservice.transaction.internal.TransferService;
import com.fintech.walletservice.user.api.dto.AuthResponse;
import com.fintech.walletservice.user.api.dto.RegisterRequest;
import com.fintech.walletservice.user.internal.AuthService;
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
class P2PTransferIntegrationTest extends AbstractIntegrationTest {

	@Autowired
	private AuthService authService;

	@Autowired
	private AddMoneyService addMoneyService;

	@Autowired
	private TransferService transferService;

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
		addMoneyService.handleGatewayCallback(
				new GatewayWebhookRequest(initiated.externalGatewayRef(), "SUCCESS", null)
		);
	}

	@Test
	void scenarioA_ConcurrentTransfers_PreventDoubleSpending() throws Exception {
		AuthResponse alice = registerRandomUser("alice");
		AuthResponse bob = registerRandomUser("bob");
		fundWallet(alice.userId(), new BigDecimal("5000.00"));

		ExecutorService executor = Executors.newFixedThreadPool(2);
		CountDownLatch readyLatch = new CountDownLatch(2);
		CountDownLatch startLatch = new CountDownLatch(1);
		AtomicInteger successCount = new AtomicInteger(0);
		AtomicInteger insufficientCount = new AtomicInteger(0);

		Runnable task1 = () -> {
			readyLatch.countDown();
			try {
				startLatch.await();
				transferService.transfer(
						alice.userId(),
						"concurrent-4000-" + UUID.randomUUID(),
						new TransferRequest(bob.email(), new BigDecimal("4000.00"), "INR")
				);
				successCount.incrementAndGet();
			} catch (InsufficientBalanceException ex) {
				insufficientCount.incrementAndGet();
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
		};

		Runnable task2 = () -> {
			readyLatch.countDown();
			try {
				startLatch.await();
				transferService.transfer(
						alice.userId(),
						"concurrent-3000-" + UUID.randomUUID(),
						new TransferRequest(bob.email(), new BigDecimal("3000.00"), "INR")
				);
				successCount.incrementAndGet();
			} catch (InsufficientBalanceException ex) {
				insufficientCount.incrementAndGet();
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
		};

		Future<?> f1 = executor.submit(task1);
		Future<?> f2 = executor.submit(task2);
		assertTrue(readyLatch.await(5, TimeUnit.SECONDS));
		startLatch.countDown(); // Fire both transfers simultaneously
		f1.get(10, TimeUnit.SECONDS);
		f2.get(10, TimeUnit.SECONDS);
		executor.shutdown();

		assertEquals(1, successCount.get(), "Exactly one transfer must succeed");
		assertEquals(1, insufficientCount.get(), "The second transfer must fail with InsufficientBalanceException");

		BigDecimal aliceFinal = walletService.getUserWalletByCurrency(alice.userId(), "INR").balance();
		BigDecimal bobFinal = walletService.getUserWalletByCurrency(bob.userId(), "INR").balance();

		assertTrue(aliceFinal.compareTo(BigDecimal.ZERO) >= 0, "Alice's balance must never go negative");
		assertEquals(0, new BigDecimal("5000.0000").compareTo(aliceFinal.add(bobFinal)), "Total money in system must be conserved");
	}

	@Test
	void scenarioB_IdempotencyReplayAndPayloadMismatch() {
		AuthResponse alice = registerRandomUser("idem-alice");
		AuthResponse bob = registerRandomUser("idem-bob");
		fundWallet(alice.userId(), new BigDecimal("5000.00"));

		String key = "idem-key-" + UUID.randomUUID();
		TransferRequest originalReq = new TransferRequest(bob.email(), new BigDecimal("1000.00"), "INR");

		// 1. First request succeeds
		IdempotencyResult<TransactionResponse> first = transferService.transfer(alice.userId(), key, originalReq);
		assertEquals(201, first.httpStatus());

		// 2. Exact replay returns cached response without debiting twice
		IdempotencyResult<TransactionResponse> replay = transferService.transfer(alice.userId(), key, originalReq);
		assertEquals(first.body().referenceId(), replay.body().referenceId());
		assertEquals(
				0,
				new BigDecimal("4000.0000").compareTo(walletService.getUserWalletByCurrency(alice.userId(), "INR").balance())
		);

		// 3. Reusing the same key with a different amount throws 422 (IdempotencyConflictException)
		TransferRequest tamperedReq = new TransferRequest(bob.email(), new BigDecimal("2000.00"), "INR");
		assertThrows(IdempotencyConflictException.class, () ->
				transferService.transfer(alice.userId(), key, tamperedReq)
		);
	}

	@Test
	void scenarioC_ConcurrentSameKeyDifferentPayload_RejectsSecondRequest() throws Exception {
		AuthResponse alice = registerRandomUser("race-idem-alice");
		AuthResponse bob = registerRandomUser("race-idem-bob");
		fundWallet(alice.userId(), new BigDecimal("5000.00"));

		String sharedKey = "race-key-" + UUID.randomUUID();
		ExecutorService executor = Executors.newFixedThreadPool(2);
		CountDownLatch readyLatch = new CountDownLatch(2);
		CountDownLatch startLatch = new CountDownLatch(1);
		AtomicInteger successCount = new AtomicInteger(0);
		AtomicInteger conflictOrInProgressCount = new AtomicInteger(0);

		Callable<Void> call1 = () -> {
			readyLatch.countDown();
			startLatch.await();
			try {
				transferService.transfer(alice.userId(), sharedKey,
						new TransferRequest(bob.email(), new BigDecimal("1000.00"), "INR"));
				successCount.incrementAndGet();
			} catch (IdempotencyConflictException | IdempotencyInProgressException ex) {
				conflictOrInProgressCount.incrementAndGet();
			}
			return null;
		};

		Callable<Void> call2 = () -> {
			readyLatch.countDown();
			startLatch.await();
			try {
				transferService.transfer(alice.userId(), sharedKey,
						new TransferRequest(bob.email(), new BigDecimal("2500.00"), "INR"));
				successCount.incrementAndGet();
			} catch ( IdempotencyConflictException | IdempotencyInProgressException ex) {
				conflictOrInProgressCount.incrementAndGet();
			}
			return null;
		};

		Future<Void> f1 = executor.submit(call1);
		Future<Void> f2 = executor.submit(call2);
		assertTrue(readyLatch.await(5, TimeUnit.SECONDS));
		startLatch.countDown();
		f1.get(10, TimeUnit.SECONDS);
		f2.get(10, TimeUnit.SECONDS);
		executor.shutdown();

		assertEquals(1, successCount.get(), "Only one request may claim the idempotency key");
		assertEquals(1, conflictOrInProgressCount.get(), "Second request must be rejected");
	}
}