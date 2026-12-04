package com.fintech.walletservice.common.observability;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

@Component
public class WalletMetrics {

	public static final String METRIC_TRANSACTIONS_TOTAL = "wallet.transactions.total";
	public static final String METRIC_RECONCILIATION_RECOVERED = "wallet.reconciliation.recovered.total";
	public static final String METRIC_IDEMPOTENCY_CONFLICTS = "wallet.idempotency.conflicts.total";

	private final MeterRegistry meterRegistry;
	private final Counter reconciliationRecoveredCounter;
	private final Counter idempotencyConflictsCounter;

	public WalletMetrics(MeterRegistry meterRegistry) {
		this.meterRegistry = meterRegistry;
		this.reconciliationRecoveredCounter = Counter.builder(METRIC_RECONCILIATION_RECOVERED)
				.description("Total stuck transactions recovered by the reconciliation job")
				.register(meterRegistry);
		this.idempotencyConflictsCounter = Counter.builder(METRIC_IDEMPOTENCY_CONFLICTS)
				.description("Total idempotency key conflicts or in-progress collisions")
				.register(meterRegistry);
	}

	public void recordTransaction(String type, String status) {
		Counter.builder(METRIC_TRANSACTIONS_TOTAL)
				.description("Total wallet transactions by type and terminal status")
				.tag("type", type)
				.tag("status", status)
				.register(meterRegistry)
				.increment();
	}

	public void incrementReconciliationRecovered() {
		reconciliationRecoveredCounter.increment();
	}

	public void incrementIdempotencyConflict() {
		idempotencyConflictsCounter.increment();
	}
}