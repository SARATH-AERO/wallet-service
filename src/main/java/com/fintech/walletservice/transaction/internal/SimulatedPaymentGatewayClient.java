package com.fintech.walletservice.transaction.internal;

import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

@Component
public class SimulatedPaymentGatewayClient {

	private final ConcurrentMap<String, GatewayInitResult> chargeResultsByRef = new ConcurrentHashMap<>();
	private final ConcurrentMap<String, GatewayInitResult> payoutResultsByRef = new ConcurrentHashMap<>();
	private final ConcurrentMap<String, GatewayStatusResult> statusOverridesByRef = new ConcurrentHashMap<>();

	public GatewayInitResult initiateCharge(String referenceId, BigDecimal amount, String currency) {
		return chargeResultsByRef.computeIfAbsent(referenceId, ref -> {
			String gatewayRef = "GW_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16).toUpperCase();
			return new GatewayInitResult(true, gatewayRef, null);
		});
	}

	public GatewayInitResult initiatePayout(
			String referenceId,
			BigDecimal amount,
			String currency,
			String bankAccountRef
	) {
		return payoutResultsByRef.computeIfAbsent(referenceId, ref -> {
			String gatewayRef = "GW_PO_" + UUID.randomUUID().toString().replace("-", "").substring(0, 14).toUpperCase();
			return new GatewayInitResult(true, gatewayRef, null);
		});
	}

	/**
	 * Queries the payment gateway by our internal referenceId to resolve stuck INITIATED or PENDING transactions.
	 */
	public GatewayStatusResult getTransactionStatus(String referenceId) {
		GatewayStatusResult override = statusOverridesByRef.get(referenceId);
		if (override != null) {
			return override;
		}

		GatewayInitResult init = chargeResultsByRef.get(referenceId);
		if (init == null) {
			init = payoutResultsByRef.get(referenceId);
		}
		if (init != null) {
			if (init.accepted()) {
				return new GatewayStatusResult(GatewayTransactionStatus.PENDING, init.externalGatewayRef(), null);
			}
			return new GatewayStatusResult(GatewayTransactionStatus.FAILED, init.externalGatewayRef(), init.failureReason());
		}

		return new GatewayStatusResult(
				GatewayTransactionStatus.NOT_FOUND,
				null,
				"Transaction not found at payment gateway"
		);
	}

	public void stubTransactionStatus(
			String referenceId,
			GatewayTransactionStatus status,
			String externalGatewayRef,
			String failureReason
	) {
		statusOverridesByRef.put(referenceId, new GatewayStatusResult(status, externalGatewayRef, failureReason));
	}

	public void clearStubs() {
		statusOverridesByRef.clear();
		chargeResultsByRef.clear();
		payoutResultsByRef.clear();
	}

	public enum GatewayTransactionStatus {
		SUCCESS,
		FAILED,
		PENDING,
		NOT_FOUND
	}

	public record GatewayInitResult(
			boolean accepted,
			String externalGatewayRef,
			String failureReason
	) {}

	public record GatewayStatusResult(
			GatewayTransactionStatus status,
			String externalGatewayRef,
			String failureReason
	) {}
}