package com.fintech.walletservice.transaction.internal;

import com.fintech.walletservice.common.observability.WalletMetrics;
import com.fintech.walletservice.transaction.api.dto.GatewayWebhookRequest;
import com.fintech.walletservice.transaction.internal.SimulatedPaymentGatewayClient.GatewayStatusResult;
import com.fintech.walletservice.wallet.WalletFacade;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

@Component
public class TransactionReconciliationJob {

	private static final Logger log = LoggerFactory.getLogger(TransactionReconciliationJob.class);
	private static final List<TransactionStatus> STUCK_STATUSES =
			List.of(TransactionStatus.INITIATED, TransactionStatus.PENDING);

	private final TransactionRepository transactionRepository;
	private final SimulatedPaymentGatewayClient gatewayClient;
	private final AddMoneyService addMoneyService;
	private final WithdrawalService withdrawalService;
	private final WalletFacade walletFacade;
	private final TransactionTemplate transactionTemplate;
	private final WalletMetrics walletMetrics;
	private final Duration stuckThreshold;
	private final int batchSize;

	public TransactionReconciliationJob(
			TransactionRepository transactionRepository,
			SimulatedPaymentGatewayClient gatewayClient,
			AddMoneyService addMoneyService,
			WithdrawalService withdrawalService,
			WalletFacade walletFacade,
			TransactionTemplate transactionTemplate,
			WalletMetrics walletMetrics,
			@Value("${app.reconciliation.stuck-threshold-seconds:60}") long stuckThresholdSeconds,
			@Value("${app.reconciliation.batch-size:50}") int batchSize
	) {
		this.transactionRepository = transactionRepository;
		this.gatewayClient = gatewayClient;
		this.addMoneyService = addMoneyService;
		this.withdrawalService = withdrawalService;
		this.walletFacade = walletFacade;
		this.transactionTemplate = transactionTemplate;
		this.walletMetrics = walletMetrics;
		this.stuckThreshold = Duration.ofSeconds(stuckThresholdSeconds);
		this.batchSize = batchSize;
	}

	@Scheduled(
			initialDelayString = "${app.reconciliation.initial-delay-ms:30000}",
			fixedDelayString = "${app.reconciliation.fixed-delay-ms:30000}"
	)
	@SchedulerLock(
			name = "reconcileStuckTransactions",
			lockAtLeastFor = "PT10S",
			lockAtMostFor = "PT2M"
	)
	public void reconcileStuckTransactions() {
		Instant cutoff = Instant.now().minus(stuckThreshold);
		List<Transaction> candidates = transactionRepository.findStuckTransactions(
				STUCK_STATUSES, cutoff, PageRequest.of(0, batchSize)
		);

		if (candidates.isEmpty()) {
			return;
		}

		log.info("Reconciliation scan found {} stuck transaction(s) older than {}", candidates.size(), cutoff);

		for (Transaction candidate : candidates) {
			try {
				reconcileSingle(candidate);
			} catch (RuntimeException ex) {
				log.error("Failed to reconcile transaction referenceId={}", candidate.getReferenceId(), ex);
			}
		}
	}

	private void reconcileSingle(Transaction candidate) {
		// 1. Network call to payment gateway strictly OUTSIDE any DB transaction
		GatewayStatusResult gatewayStatus = gatewayClient.getTransactionStatus(candidate.getReferenceId());

		if (gatewayStatus.status() == SimulatedPaymentGatewayClient.GatewayTransactionStatus.PENDING
				&& candidate.getStatus() == TransactionStatus.PENDING) {
			return; // Still legitimately pending at the gateway
		}

		// 2. Short pessimistic-locked DB transaction to apply the resolved outcome
		transactionTemplate.executeWithoutResult(status -> {
			Transaction txn = transactionRepository.findByIdForUpdate(candidate.getId()).orElse(null);
			if (txn == null || !STUCK_STATUSES.contains(txn.getStatus())) {
				return; // Webhook already settled or failed this row while we queried the gateway
			}

			String resolvedGatewayRef = (gatewayStatus.externalGatewayRef() != null)
					? gatewayStatus.externalGatewayRef()
					: txn.getExternalGatewayRef();

			switch (gatewayStatus.status()) {
			case PENDING -> {
				// INITIATED row was actually accepted by the gateway before timeout
				if (txn.getStatus() == TransactionStatus.INITIATED && resolvedGatewayRef != null) {
					txn.markPending(resolvedGatewayRef);
					transactionRepository.save(txn);
					walletMetrics.incrementReconciliationRecovered();
				}
			}
			case SUCCESS -> {
				if (txn.getStatus() == TransactionStatus.INITIATED) {
					if (resolvedGatewayRef == null) {
						log.warn("Gateway reported SUCCESS without externalGatewayRef for referenceId={}", txn.getReferenceId());
						return;
					}
					txn.markPending(resolvedGatewayRef);
				}
				delegateToWebhookSettlement(txn, new GatewayWebhookRequest(resolvedGatewayRef, "SUCCESS", null));
				walletMetrics.incrementReconciliationRecovered();
			}
			case FAILED, NOT_FOUND -> {
				String reason = gatewayStatus.failureReason() != null
						? gatewayStatus.failureReason()
						: (gatewayStatus.status() == SimulatedPaymentGatewayClient.GatewayTransactionStatus.NOT_FOUND
						? "Transaction not found at gateway during reconciliation"
						: "Transaction failed at gateway during reconciliation");

				txn.attachExternalGatewayRefIfMissing(resolvedGatewayRef);

				if (txn.getStatus() == TransactionStatus.INITIATED) {
					if (txn.getType() == TransactionType.WITHDRAWAL) {
						walletFacade.releaseReservedFunds(txn.getSourceWalletId(), txn.getAmount());
					}
					txn.markFailed(reason);
					transactionRepository.save(txn);
					walletMetrics.recordTransaction(txn.getType().name(), TransactionStatus.FAILED.name());
				} else {
					delegateToWebhookSettlement(txn, new GatewayWebhookRequest(resolvedGatewayRef, "FAILED", reason));
				}
				walletMetrics.incrementReconciliationRecovered();
			}			}
		});
	}

	private void delegateToWebhookSettlement(Transaction lockedTxn, GatewayWebhookRequest callbackRequest) {
		switch (lockedTxn.getType()) {
		case ADD_MONEY -> addMoneyService.processGatewayCallback(lockedTxn, callbackRequest);
		case WITHDRAWAL -> withdrawalService.processGatewayCallback(lockedTxn, callbackRequest);
		default -> log.error("Data integrity alert: unexpected non-gateway transaction type {} in status {} for referenceId={}",
				lockedTxn.getType(), lockedTxn.getStatus(), lockedTxn.getReferenceId());
		}
	}
}