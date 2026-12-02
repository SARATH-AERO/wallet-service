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

	public GatewayInitResult initiateCharge(String referenceId, BigDecimal amount, String currency) {
		return chargeResultsByRef.computeIfAbsent(referenceId, ref -> {
			String gatewayRef = "GW_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16).toUpperCase();
			return new GatewayInitResult(true, gatewayRef, null);
		});
	}

	/**
	 * Simulates initiating a bank payout with an external payment gateway.
	 * Deduplicates by referenceId so crash-recovery retries return the original gateway reference
	 * instead of initiating a duplicate bank payout.
	 */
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

	public record GatewayInitResult(
			boolean accepted,
			String externalGatewayRef,
			String failureReason
	) {}
}