package com.fintech.walletservice.transaction.internal;

import com.fintech.walletservice.common.exception.InvalidTransactionStateException;
import com.fintech.walletservice.common.exception.RefundExceedsRemainingAmountException;
import com.fintech.walletservice.common.exception.ResourceNotFoundException;
import com.fintech.walletservice.common.observability.WalletMetrics;
import com.fintech.walletservice.common.util.MoneyUtils;
import com.fintech.walletservice.idempotency.IdempotencyFacade;
import com.fintech.walletservice.idempotency.IdempotencyFacade.IdempotencyResult;
import com.fintech.walletservice.ledger.LedgerFacade;
import com.fintech.walletservice.merchant.MerchantFacade;
import com.fintech.walletservice.transaction.api.dto.MerchantPaymentRequest;
import com.fintech.walletservice.transaction.api.dto.RefundRequest;
import com.fintech.walletservice.transaction.api.dto.ReversalRequest;
import com.fintech.walletservice.transaction.api.dto.TransactionResponse;
import com.fintech.walletservice.user.UserFacade;
import com.fintech.walletservice.wallet.WalletFacade;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.util.Set;
import java.util.UUID;

@Service
public class MerchantPaymentService {

	private static final Set<String> SUPPORTED_CURRENCIES = Set.of("INR");

	private final TransactionRepository transactionRepository;
	private final UserFacade userFacade;
	private final MerchantFacade merchantFacade;
	private final WalletFacade walletFacade;
	private final LedgerFacade ledgerFacade;
	private final IdempotencyFacade idempotencyFacade;
	private final TransactionTemplate transactionTemplate;

	private final WalletMetrics walletMetrics;

	@Autowired
	public MerchantPaymentService(
			TransactionRepository transactionRepository,
			UserFacade userFacade,
			MerchantFacade merchantFacade,
			WalletFacade walletFacade,
			LedgerFacade ledgerFacade,
			IdempotencyFacade idempotencyFacade,
			TransactionTemplate transactionTemplate,
			WalletMetrics walletMetrics
	) {
		this.transactionRepository = transactionRepository;
		this.userFacade = userFacade;
		this.merchantFacade = merchantFacade;
		this.walletFacade = walletFacade;
		this.ledgerFacade = ledgerFacade;
		this.idempotencyFacade = idempotencyFacade;
		this.transactionTemplate = transactionTemplate;
		this.walletMetrics = walletMetrics;
	}

	MerchantPaymentService(
			TransactionRepository transactionRepository,
			UserFacade userFacade,
			MerchantFacade merchantFacade,
			WalletFacade walletFacade,
			LedgerFacade ledgerFacade,
			IdempotencyFacade idempotencyFacade,
			TransactionTemplate transactionTemplate
	) {
		this(transactionRepository, userFacade, merchantFacade, walletFacade, ledgerFacade,
				idempotencyFacade, transactionTemplate, new WalletMetrics(new SimpleMeterRegistry()));
	}

	public IdempotencyResult<TransactionResponse> payMerchant(
			Long customerUserId,
			String idempotencyKey,
			MerchantPaymentRequest request
	) {
		String currency = (request.currency() == null || request.currency().isBlank())
				? "INR"
				: request.currency().toUpperCase().trim();

		if (!SUPPORTED_CURRENCIES.contains(currency)) {
			throw new IllegalArgumentException("Unsupported currency for merchant payment: " + currency);
		}

		BigDecimal scaledAmount = MoneyUtils.requirePositiveScale4(request.amount(), "Amount");
		MerchantPaymentRequest normalizedRequest = new MerchantPaymentRequest(
				request.merchantCode().trim().toUpperCase(),
				scaledAmount,
				currency
		);

		// 1. Inside payMerchant / executeMerchantPayment:
		String trimmedKey = (idempotencyKey == null) ? "" : idempotencyKey.trim();
		return idempotencyFacade.executeIdempotent(
				customerUserId,
				trimmedKey,
				normalizedRequest,
				HttpStatus.CREATED.value(),
				TransactionResponse.class,
				() -> executeMerchantPayment(customerUserId, trimmedKey, normalizedRequest)
		);
	}

	private TransactionResponse executeMerchantPayment(
			Long customerUserId,
			String idempotencyKey,
			MerchantPaymentRequest request
	) {
		return transactionTemplate.execute(status -> {
			userFacade.ensureUserActive(customerUserId);
			Long customerWalletId = walletFacade.getActiveWalletIdByUserAndCurrency(customerUserId, request.currency());
			Long merchantWalletId = merchantFacade.getActiveMerchantWalletId(request.merchantCode());

			if (customerWalletId.equals(merchantWalletId)) {
				throw new IllegalArgumentException("Cannot pay your own merchant wallet");
			}

			var balances = walletFacade.executeAtomicWalletTransferByIds(
					customerWalletId, merchantWalletId, request.amount()
			);

			Transaction txn = Transaction.builder()
					.referenceId(generateReferenceId())
					.initiatedByUserId(customerUserId)
					.idempotencyKey(idempotencyKey)
					.type(TransactionType.MERCHANT_PAYMENT)
					.sourceWalletId(customerWalletId)
					.destinationWalletId(merchantWalletId)
					.merchantCode(request.merchantCode())
					.amount(request.amount())
					.currency(request.currency())
					.status(TransactionStatus.SUCCESS)
					.build();

			Transaction savedTxn = transactionRepository.save(txn);

			ledgerFacade.recordDoubleEntry(
					savedTxn.getId(),
					customerWalletId,
					balances.sourceBalanceAfter(),
					merchantWalletId,
					balances.destinationBalanceAfter(),
					request.amount(),
					request.currency()
			);

			walletMetrics.recordTransaction(savedTxn.getType().name(), savedTxn.getStatus().name());

			TransactionResponse response = TransactionResponse.from(savedTxn);
			idempotencyFacade.completeInCurrentTransaction(
					customerUserId, idempotencyKey, HttpStatus.CREATED.value(), response
			);
			return response;
		});
	}

	public IdempotencyResult<TransactionResponse> refundMerchantPayment(
			Long callerUserId,
			boolean isAdmin,
			String originalReferenceId,
			String idempotencyKey,
			RefundRequest request
	) {
		BigDecimal scaledAmount = MoneyUtils.requirePositiveScale4(request.amount(), "Refund amount");
		String normalizedRef = originalReferenceId.trim();
		String normalizedReason = request.reason().trim();

		RefundIdempotencyPayload idempotencyPayload =
				new RefundIdempotencyPayload(normalizedRef, scaledAmount, normalizedReason);

		// 2. Inside refundMerchantPayment / executePartialRefund:
		String trimmedKey = (idempotencyKey == null) ? "" : idempotencyKey.trim();

		return idempotencyFacade.executeIdempotent(
				callerUserId,
				trimmedKey,
				idempotencyPayload,
				HttpStatus.CREATED.value(),
				TransactionResponse.class,
				() -> executePartialRefund(callerUserId, isAdmin, trimmedKey, normalizedRef, scaledAmount)
		);
	}

	private TransactionResponse executePartialRefund(
			Long callerUserId,
			boolean isAdmin,
			String idempotencyKey,
			String originalReferenceId,
			BigDecimal refundAmount
	) {
		return transactionTemplate.execute(status -> {
			Transaction originalTxn = transactionRepository.findByReferenceIdForUpdate(originalReferenceId)
					.orElseThrow(() -> new ResourceNotFoundException("Transaction not found: " + originalReferenceId));

			if (originalTxn.getType() != TransactionType.MERCHANT_PAYMENT) {
				throw new InvalidTransactionStateException("Only MERCHANT_PAYMENT transactions can be refunded");
			}
			if (originalTxn.getStatus() != TransactionStatus.SUCCESS) {
				throw new InvalidTransactionStateException(
						"Only SUCCESS transactions can be refunded (current: " + originalTxn.getStatus() + ")"
				);
			}
			if (!isAdmin && !walletFacade.isWalletOwnedByUser(originalTxn.getDestinationWalletId(), callerUserId)) {
				throw new AccessDeniedException("Only the receiving merchant or an admin can refund this payment");
			}
			userFacade.ensureUserActive(callerUserId);

			BigDecimal remaining = originalTxn.getRemainingRefundableAmount();
			if (refundAmount.compareTo(remaining) > 0) {
				throw new RefundExceedsRemainingAmountException(
						"Refund amount " + refundAmount + " exceeds remaining refundable amount " + remaining
				);
			}

			Long merchantWalletId = originalTxn.getDestinationWalletId();
			Long customerWalletId = originalTxn.getSourceWalletId();

			var balances = walletFacade.executeAtomicWalletTransferByIds(
					merchantWalletId, customerWalletId, refundAmount
			);

			originalTxn.recordRefund(refundAmount);
			transactionRepository.save(originalTxn);

			Transaction refundTxn = Transaction.builder()
					.referenceId(generateReferenceId())
					.initiatedByUserId(callerUserId)
					.idempotencyKey(idempotencyKey)
					.type(TransactionType.REFUND)
					.sourceWalletId(merchantWalletId)
					.destinationWalletId(customerWalletId)
					.merchantCode(originalTxn.getMerchantCode())
					.amount(refundAmount)
					.currency(originalTxn.getCurrency())
					.status(TransactionStatus.SUCCESS)
					.parentTransactionId(originalTxn.getId())
					.build();

			Transaction savedRefundTxn = transactionRepository.save(refundTxn);

			ledgerFacade.recordDoubleEntry(
					savedRefundTxn.getId(),
					merchantWalletId,
					balances.sourceBalanceAfter(),
					customerWalletId,
					balances.destinationBalanceAfter(),
					refundAmount,
					originalTxn.getCurrency()
			);

			walletMetrics.recordTransaction(savedRefundTxn.getType().name(), savedRefundTxn.getStatus().name());;

			TransactionResponse response = TransactionResponse.from(savedRefundTxn);
			idempotencyFacade.completeInCurrentTransaction(
					callerUserId, idempotencyKey, HttpStatus.CREATED.value(), response
			);
			return response;
		});
	}

	public IdempotencyResult<TransactionResponse> reverseP2PTransfer(
			Long adminUserId,
			String originalReferenceId,
			String idempotencyKey,
			ReversalRequest request
	) {
		String normalizedRef = originalReferenceId.trim();
		String reason = (request != null && request.reason() != null) ? request.reason().trim() : null;
		ReversalIdempotencyPayload idempotencyPayload = new ReversalIdempotencyPayload(normalizedRef, reason);

		// 3. Inside reverseP2PTransfer / executeP2PReversal:
		String trimmedKey = (idempotencyKey == null) ? "" : idempotencyKey.trim();
		return idempotencyFacade.executeIdempotent(
				adminUserId,
				trimmedKey,
				idempotencyPayload,
				HttpStatus.CREATED.value(),
				TransactionResponse.class,
				() -> executeP2PReversal(adminUserId, trimmedKey, normalizedRef)
		);
	}

	private TransactionResponse executeP2PReversal(
			Long adminUserId,
			String idempotencyKey,
			String originalReferenceId
	) {
		return transactionTemplate.execute(status -> {
			Transaction originalTxn = transactionRepository.findByReferenceIdForUpdate(originalReferenceId)
					.orElseThrow(() -> new ResourceNotFoundException("Transaction not found: " + originalReferenceId));

			if (originalTxn.getType() != TransactionType.P2P_TRANSFER) {
				throw new InvalidTransactionStateException("Only P2P_TRANSFER transactions can be reversed");
			}
			if (originalTxn.getStatus() != TransactionStatus.SUCCESS) {
				throw new InvalidTransactionStateException(
						"Only SUCCESS transactions can be reversed (current: " + originalTxn.getStatus() + ")"
				);
			}

			Long senderWalletId = originalTxn.getSourceWalletId();
			Long receiverWalletId = originalTxn.getDestinationWalletId();
			BigDecimal amount = originalTxn.getAmount();

			var balances = walletFacade.executeAtomicWalletTransferByIds(
					receiverWalletId, senderWalletId, amount
			);

			originalTxn.markReversed();
			transactionRepository.save(originalTxn);

			Transaction reversalTxn = Transaction.builder()
					.referenceId(generateReferenceId())
					.initiatedByUserId(adminUserId)
					.idempotencyKey(idempotencyKey)
					.type(TransactionType.REVERSAL)
					.sourceWalletId(receiverWalletId)
					.destinationWalletId(senderWalletId)
					.amount(amount)
					.currency(originalTxn.getCurrency())
					.status(TransactionStatus.SUCCESS)
					.parentTransactionId(originalTxn.getId())
					.build();

			Transaction savedReversalTxn = transactionRepository.save(reversalTxn);

			ledgerFacade.recordDoubleEntry(
					savedReversalTxn.getId(),
					receiverWalletId,
					balances.sourceBalanceAfter(),
					senderWalletId,
					balances.destinationBalanceAfter(),
					amount,
					originalTxn.getCurrency()
			);

			walletMetrics.recordTransaction(savedReversalTxn.getType().name(), savedReversalTxn.getStatus().name());
			walletMetrics.recordTransaction(originalTxn.getType().name(), originalTxn.getStatus().name());

			TransactionResponse response = TransactionResponse.from(savedReversalTxn);
			idempotencyFacade.completeInCurrentTransaction(
					adminUserId, idempotencyKey, HttpStatus.CREATED.value(), response
			);
			return response;
		});
	}

	private String generateReferenceId() {
		return "TXN_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16).toUpperCase();
	}

	private record RefundIdempotencyPayload(String referenceId, BigDecimal amount, String reason) {}

	private record ReversalIdempotencyPayload(String referenceId, String reason) {}
}