package com.fintech.walletservice.transaction.internal;

import com.fintech.walletservice.common.exception.ResourceNotFoundException;
import com.fintech.walletservice.common.exception.TransactionNotReadyException;
import com.fintech.walletservice.common.observability.WalletMetrics;
import com.fintech.walletservice.common.util.MoneyUtils;
import com.fintech.walletservice.idempotency.IdempotencyFacade;
import com.fintech.walletservice.idempotency.IdempotencyFacade.IdempotencyResult;
import com.fintech.walletservice.ledger.LedgerFacade;
import com.fintech.walletservice.transaction.api.dto.GatewayWebhookRequest;
import com.fintech.walletservice.transaction.api.dto.TransactionResponse;
import com.fintech.walletservice.transaction.api.dto.WithdrawalRequest;
import com.fintech.walletservice.user.UserFacade;
import com.fintech.walletservice.wallet.WalletFacade;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.util.Set;
import java.util.UUID;

@Service
public class WithdrawalService {

	private static final Logger log = LoggerFactory.getLogger(WithdrawalService.class);
	private static final Long SYSTEM_ESCROW_USER_ID = 1L;
	private static final Set<String> SUPPORTED_CURRENCIES = Set.of("INR");

	private final TransactionRepository transactionRepository;
	private final UserFacade userFacade;
	private final WalletFacade walletFacade;
	private final LedgerFacade ledgerFacade;
	private final IdempotencyFacade idempotencyFacade;
	private final SimulatedPaymentGatewayClient gatewayClient;
	private final TransactionTemplate transactionTemplate;

	private final WalletMetrics walletMetrics;

	@Autowired
	public WithdrawalService(
			TransactionRepository transactionRepository,
			UserFacade userFacade,
			WalletFacade walletFacade,
			LedgerFacade ledgerFacade,
			IdempotencyFacade idempotencyFacade,
			SimulatedPaymentGatewayClient gatewayClient,
			TransactionTemplate transactionTemplate,
			WalletMetrics walletMetrics
	) {
		this.transactionRepository = transactionRepository;
		this.userFacade = userFacade;
		this.walletFacade = walletFacade;
		this.ledgerFacade = ledgerFacade;
		this.idempotencyFacade = idempotencyFacade;
		this.gatewayClient = gatewayClient;
		this.transactionTemplate = transactionTemplate;
		this.walletMetrics = walletMetrics;
	}

	WithdrawalService(
			TransactionRepository transactionRepository,
			UserFacade userFacade,
			WalletFacade walletFacade,
			LedgerFacade ledgerFacade,
			IdempotencyFacade idempotencyFacade,
			SimulatedPaymentGatewayClient gatewayClient,
			TransactionTemplate transactionTemplate
	) {
		this(transactionRepository, userFacade, walletFacade, ledgerFacade, idempotencyFacade,
				gatewayClient, transactionTemplate, new WalletMetrics(new SimpleMeterRegistry()));
	}

	public IdempotencyResult<TransactionResponse> initiateWithdrawal(
			Long userId,
			String idempotencyKey,
			WithdrawalRequest request
	) {
		String currency = (request.currency() == null || request.currency().isBlank())
				? "INR"
				: request.currency().toUpperCase().trim();

		if (!SUPPORTED_CURRENCIES.contains(currency)) {
			throw new IllegalArgumentException("Unsupported currency for withdrawal: " + currency);
		}

		BigDecimal scaledAmount = MoneyUtils.requirePositiveScale4(request.amount(), "Amount");
		WithdrawalRequest normalizedRequest = new WithdrawalRequest(
				scaledAmount,
				currency,
				request.bankAccountRef().trim()
		);

		String trimmedKey = (idempotencyKey == null) ? "" : idempotencyKey.trim();
		return idempotencyFacade.executeIdempotent(
				userId,
				trimmedKey,
				normalizedRequest,
				HttpStatus.ACCEPTED.value(),
				TransactionResponse.class,
				() -> executeWithdrawal(userId, trimmedKey, normalizedRequest)
		);
	}

	/**
	 * 3-Step Transaction Boundary Split:
	 * Step A (DB Tx): Validate active user/wallet, reserve funds, save Transaction (INITIATED).
	 * Step B (No Tx): Call external payment gateway using referenceId as idempotency key.
	 * Step C (DB Tx): Lock row; on accepted -> PENDING; on sync rejection -> FAILED + release funds;
	 *                 on timeout -> leave INITIATED with funds reserved for Slice 6 reconciliation.
	 */
	private TransactionResponse executeWithdrawal(Long userId, String idempotencyKey, WithdrawalRequest request) {
		String generatedRef = "TXN_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16).toUpperCase();

		// Step A: Idempotently check existing row, reserve funds, and persist INITIATED withdrawal
		Transaction initiatedTxn = transactionTemplate.execute(status -> {
			if (idempotencyKey != null) {
				var existing = transactionRepository.findByInitiatedByUserIdAndIdempotencyKey(userId, idempotencyKey);
				if (existing.isPresent()) {
					return existing.get();
				}
			}

			userFacade.ensureUserActive(userId);

			Long userWalletId = walletFacade.getActiveWalletIdByUserAndCurrency(userId, request.currency());
			Long escrowWalletId = walletFacade.getActiveWalletIdByUserAndCurrency(SYSTEM_ESCROW_USER_ID, request.currency());

			walletFacade.reserveFunds(userWalletId, request.amount());

			Transaction txn = Transaction.builder()
					.referenceId(generatedRef)
					.initiatedByUserId(userId)
					.idempotencyKey(idempotencyKey)
					.type(TransactionType.WITHDRAWAL)
					.sourceWalletId(userWalletId)
					.destinationWalletId(escrowWalletId)
					.amount(request.amount())
					.currency(request.currency())
					.bankAccountRef(request.bankAccountRef())
					.status(TransactionStatus.INITIATED)
					.build();

			return transactionRepository.save(txn);
		});

		// If recovered row already progressed past INITIATED, return it directly without re-calling gateway
		if (initiatedTxn.getStatus() != TransactionStatus.INITIATED) {
			return TransactionResponse.from(initiatedTxn);
		}

		String referenceId = initiatedTxn.getReferenceId();

		// Step B: Call external gateway OUTSIDE any DB transaction
		SimulatedPaymentGatewayClient.GatewayInitResult gatewayResult;
		try {
			gatewayResult = gatewayClient.initiatePayout(
					referenceId,
					request.amount(),
					request.currency(),
					request.bankAccountRef()
			);
		} catch (GatewayTimeoutException ex) {
			log.warn("Gateway timeout during withdrawal initiation for referenceId={}. "
					+ "Leaving transaction INITIATED with funds reserved for reconciliation.", referenceId, ex);
			return TransactionResponse.from(initiatedTxn);
		} catch (RuntimeException ex) {
			log.error("Unexpected error calling gateway for referenceId={}. "
					+ "Leaving transaction INITIATED with funds reserved for reconciliation.", referenceId, ex);
			return TransactionResponse.from(initiatedTxn);
		}

		// Step C: Apply definitive gateway response in a second short DB transaction
		SimulatedPaymentGatewayClient.GatewayInitResult finalResult = gatewayResult;
		Transaction updatedTxn = transactionTemplate.execute(status -> {
			Transaction txn = transactionRepository.findByIdForUpdate(initiatedTxn.getId())
					.orElseThrow(() -> new IllegalStateException("Transaction not found: " + initiatedTxn.getId()));

			if (txn.getStatus() != TransactionStatus.INITIATED) {
				return txn;
			}

			if (finalResult.accepted()) {
				txn.markPending(finalResult.externalGatewayRef());
				return transactionRepository.save(txn);
			} else {
				String reason = finalResult.failureReason() != null
						? finalResult.failureReason()
						: "Gateway rejected payout request";
				txn.markFailed(reason);
				walletFacade.releaseReservedFunds(txn.getSourceWalletId(), txn.getAmount());
				Transaction saved = transactionRepository.save(txn);
				walletMetrics.recordTransaction(saved.getType().name(), saved.getStatus().name());
				return saved;
			}
		});

		return TransactionResponse.from(updatedTxn);
	}

	/**
	 * Direct entry point for withdrawal callbacks (acquires FOR UPDATE lock).
	 */
	@Transactional
	public void handleGatewayCallback(GatewayWebhookRequest request) {
		Transaction txn = transactionRepository.findByExternalGatewayRefForUpdate(request.externalGatewayRef())
				.orElseThrow(() -> new ResourceNotFoundException(
						"Transaction not found for gateway ref: " + request.externalGatewayRef()
				));
		processGatewayCallback(txn, request);
	}

	/**
	 * Processes an already-locked WITHDRAWAL transaction inside an active DB transaction.
	 */
	@Transactional(propagation = Propagation.MANDATORY)
	void processGatewayCallback(Transaction txn, GatewayWebhookRequest request) {
		if (txn.getStatus() == TransactionStatus.INITIATED) {
			throw new TransactionNotReadyException(
					"Transaction " + txn.getReferenceId() + " is still initializing; retry webhook"
			);
		}
		/**
		 * Idempotency guard (FR-22): only PENDING withdrawals can settle or release
		 * 		 Since we already ruled out `INITIATED` in the first check, reaching this line with `status != PENDING` means the transaction is already in a **final/terminal state** (`SUCCESS`, `FAILED`, or `REVERSED`).
		 * 		Idempotency: Ensuring that receiving the exact same webhook event multiple times produces the same final state as receiving it once—without processing the money twice.
 		 */

		if (txn.getStatus() != TransactionStatus.PENDING) {
			return;
		}

		if ("SUCCESS".equalsIgnoreCase(request.status())) {
			Long userWalletId = txn.getSourceWalletId();
			Long escrowWalletId = txn.getDestinationWalletId();

			var balances = walletFacade.settleReservedWithdrawal(
					userWalletId, escrowWalletId, txn.getAmount()
			);

			ledgerFacade.recordDoubleEntry(
					txn.getId(),
					userWalletId,
					balances.sourceBalanceAfter(),
					escrowWalletId,
					balances.destinationBalanceAfter(),
					txn.getAmount(),
					txn.getCurrency()
			);

			txn.markSuccess();
		} else if ("FAILED".equalsIgnoreCase(request.status())) {
			walletFacade.releaseReservedFunds(txn.getSourceWalletId(), txn.getAmount());
			txn.markFailed(request.failureReason() != null ? request.failureReason() : "Payout failed at gateway");
		} else {
			throw new IllegalArgumentException("Unsupported webhook status: " + request.status());
		}

		transactionRepository.save(txn);
		walletMetrics.recordTransaction(txn.getType().name(), txn.getStatus().name());
	}
}