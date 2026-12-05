package com.fintech.walletservice.transaction;

import com.fintech.walletservice.AbstractIntegrationTest;
import com.fintech.walletservice.common.observability.WalletMetrics;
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
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class LoadAndBottleneckStressTest extends AbstractIntegrationTest {

	private static final Logger log = LoggerFactory.getLogger(LoadAndBottleneckStressTest.class);

	@Autowired
	private AuthService authService;

	@Autowired
	private AddMoneyService addMoneyService;

	@Autowired
	private GatewayWebhookService gatewayWebhookService;

	@Autowired
	private TransferService transferService;

	@Autowired
	private MeterRegistry meterRegistry;

	@Autowired
	private JdbcTemplate jdbcTemplate;

	@Autowired
	private MockMvc mockMvc;

	private AuthResponse registerUser(String prefix, int index) {
		String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 6);
		String mobile = "9" + String.format("%09d", Math.abs((prefix + index + suffix).hashCode()) % 1_000_000_000);
		return authService.register(new RegisterRequest(
				prefix + "-" + index,
				prefix + "-" + index + "-" + suffix + "@example.com",
				mobile,
				"StrongPass123"
		));
	}

	@Test
	void burstTest_ConcurrentAddMoneyEscrowContentionVsDisjointP2PTransfers() throws Exception {
		int p2pPairs = 30;
		int escrowAddMoneyCount = 30;
		int totalConcurrentTasks = p2pPairs + escrowAddMoneyCount;

		// 1. Setup 30 disjoint sender/receiver pairs (funded with ₹1,000 each) for parallel P2P transfers
		List<AuthResponse> p2pSenders = new ArrayList<>(p2pPairs);
		List<AuthResponse> p2pReceivers = new ArrayList<>(p2pPairs);
		for (int i = 0; i < p2pPairs; i++) {
			AuthResponse sender = registerUser("p2p-s", i);
			AuthResponse receiver = registerUser("p2p-r", i);
			TransactionResponse init = addMoneyService.initiateAddMoney(
					sender.userId(), "seed-" + UUID.randomUUID(), new AddMoneyRequest(new BigDecimal("1000.00"), "INR")
			).body();
			gatewayWebhookService.handleWebhook(new GatewayWebhookRequest(init.externalGatewayRef(), "SUCCESS", null));
			p2pSenders.add(sender);
			p2pReceivers.add(receiver);
		}

		// 2. Setup 30 pending Add-Money transactions that will all settle simultaneously against Escrow Wallet id=1
		List<String> pendingGatewayRefs = new ArrayList<>(escrowAddMoneyCount);
		for (int i = 0; i < escrowAddMoneyCount; i++) {
			AuthResponse user = registerUser("escrow-u", i);
			TransactionResponse init = addMoneyService.initiateAddMoney(
					user.userId(), "burst-add-" + UUID.randomUUID(), new AddMoneyRequest(new BigDecimal("500.00"), "INR")
			).body();
			pendingGatewayRefs.add(init.externalGatewayRef());
		}

		// 3. Fire all 60 operations concurrently at the exact same instant
		ExecutorService executor = Executors.newFixedThreadPool(totalConcurrentTasks);
		CountDownLatch readyLatch = new CountDownLatch(totalConcurrentTasks);
		CountDownLatch startLatch = new CountDownLatch(1);

		List<Long> p2pLatenciesMs = Collections.synchronizedList(new ArrayList<>());
		List<Long> escrowLatenciesMs = Collections.synchronizedList(new ArrayList<>());
		AtomicInteger p2pSuccess = new AtomicInteger();
		AtomicInteger escrowSuccess = new AtomicInteger();
		AtomicInteger lockContentionTimeouts = new AtomicInteger();

		List<Future<?>> futures = new ArrayList<>(totalConcurrentTasks);

		// Disjoint P2P Transfer tasks (lock separate wallet pairs -> high parallelism)
		for (int i = 0; i < p2pPairs; i++) {
			final AuthResponse sender = p2pSenders.get(i);
			final AuthResponse receiver = p2pReceivers.get(i);
			futures.add(executor.submit(() -> {
				readyLatch.countDown();
				try {
					startLatch.await();
					long startNs = System.nanoTime();
					transferService.transfer(
							sender.userId(),
							"burst-p2p-" + UUID.randomUUID(),
							new TransferRequest(receiver.email(), new BigDecimal("250.00"), "INR")
					);
					p2pLatenciesMs.add(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNs));
					p2pSuccess.incrementAndGet();
				} catch (PessimisticLockingFailureException ex) {
					lockContentionTimeouts.incrementAndGet();
				} catch (InterruptedException e) {
					Thread.currentThread().interrupt();
				}
			}));
		}

		// Escrow Webhook Settlement tasks (ALL 30 contend on SELECT ... FOR UPDATE on wallets.id = 1!)
		for (int i = 0; i < escrowAddMoneyCount; i++) {
			final String gwRef = pendingGatewayRefs.get(i);
			futures.add(executor.submit(() -> {
				readyLatch.countDown();
				try {
					startLatch.await();
					long startNs = System.nanoTime();
					gatewayWebhookService.handleWebhook(new GatewayWebhookRequest(gwRef, "SUCCESS", null));
					escrowLatenciesMs.add(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNs));
					escrowSuccess.incrementAndGet();
				} catch (PessimisticLockingFailureException ex) {
					lockContentionTimeouts.incrementAndGet();
				} catch (InterruptedException e) {
					Thread.currentThread().interrupt();
				}
			}));
		}

		assertTrue(readyLatch.await(10, TimeUnit.SECONDS));
		long burstStartNs = System.nanoTime();
		startLatch.countDown();

		for (Future<?> f : futures) {
			f.get(30, TimeUnit.SECONDS);
		}
		long totalBurstMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - burstStartNs);
		executor.shutdown();

		// 4. Inspect Micrometer / Prometheus metrics & HikariCP pool stats
		double p2pRecorded = meterRegistry.counter(
				WalletMetrics.METRIC_TRANSACTIONS_TOTAL, "type", "P2P_TRANSFER", "status", "SUCCESS"
		).count();
		double addMoneyRecorded = meterRegistry.counter(
				WalletMetrics.METRIC_TRANSACTIONS_TOTAL, "type", "ADD_MONEY", "status", "SUCCESS"
		).count();

		String prometheusScrape = mockMvc.perform(get("/actuator/prometheus"))
				.andExpect(status().isOk())
				.andReturn()
				.getResponse()
				.getContentAsString();

		String hikariMetrics = prometheusScrape.lines()
				.filter(line -> line.startsWith("hikaricp_connections") || line.startsWith("wallet_transactions_total"))
				.reduce((a, b) -> a + "\n" + b)
				.orElse("No metrics found");

		log.info("""
				================ BURST & BOTTLENECK REPORT ================
				Total burst wall time        : {} ms
				Disjoint P2P succeeded       : {}/{} | avg={} ms, p95={} ms, max={} ms
				Escrow Add-Money succeeded   : {}/{} | avg={} ms, p95={} ms, max={} ms
				Pessimistic lock timeouts    : {}
				Micrometer P2P_TRANSFER count: {}
				Micrometer ADD_MONEY count   : {}
				--- /actuator/prometheus snapshot ---
				{}
				===========================================================
				""",
				totalBurstMs,
				p2pSuccess.get(), p2pPairs, avg(p2pLatenciesMs), p95(p2pLatenciesMs), max(p2pLatenciesMs),
				escrowSuccess.get(), escrowAddMoneyCount, avg(escrowLatenciesMs), p95(escrowLatenciesMs), max(escrowLatenciesMs),
				lockContentionTimeouts.get(),
				p2pRecorded,
				addMoneyRecorded,
				hikariMetrics
		);

		// 5. Verify zero money lost: global double-entry invariant still holds 100% under burst load
		BigDecimal globalCredits = jdbcTemplate.queryForObject(
				"SELECT COALESCE(SUM(amount), 0.0000) FROM ledger_entries WHERE entry_type = 'CREDIT'",
				BigDecimal.class
		);
		BigDecimal globalDebits = jdbcTemplate.queryForObject(
				"SELECT COALESCE(SUM(amount), 0.0000) FROM ledger_entries WHERE entry_type = 'DEBIT'",
				BigDecimal.class
		);
		assertEquals(0, globalCredits.compareTo(globalDebits), "Double-entry invariant must hold under burst load");
		assertTrue(p2pSuccess.get() > 0 && escrowSuccess.get() > 0);
	}

	private long avg(List<Long> values) {
		return values.isEmpty() ? 0 : (long) values.stream().mapToLong(Long::longValue).average().orElse(0);
	}

	private long p95(List<Long> values) {
		if (values.isEmpty()) return 0;
		List<Long> sorted = new ArrayList<>(values);
		Collections.sort(sorted);
		int idx = Math.min(sorted.size() - 1, (int) Math.ceil(sorted.size() * 0.95) - 1);
		return sorted.get(idx);
	}

	private long max(List<Long> values) {
		return values.isEmpty() ? 0 : values.stream().mapToLong(Long::longValue).max().orElse(0);
	}
}