package com.fintech.walletservice.transaction.internal;

import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.UUID;

@Component
public class SimulatedPaymentGatewayClient {

	public GatewayInitResult initiateCharge(String referenceId, BigDecimal amount, String currency) {
		// Simulate an external payment gateway returning PENDING + a gateway reference ID
		String gatewayRef = "GW_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16).toUpperCase();
		return new GatewayInitResult(true, gatewayRef, null);
	}

	/**
	 * Simulates initiating a bank payout with an external payment gateway.
	 * Passes referenceId as the gateway idempotency key to prevent duplicate bank payouts on retries.
	 * May return accepted=false (synchronous rejection) or throw GatewayTimeoutException.
	 */
	public GatewayInitResult initiatePayout(
			String referenceId,
			BigDecimal amount,
			String currency,
			String bankAccountRef
	) {
		String gatewayRef = "GW_PO_" + UUID.randomUUID().toString().replace("-", "").substring(0, 14).toUpperCase();
		return new GatewayInitResult(true, gatewayRef, null);
	}

	public record GatewayInitResult(
			boolean accepted,
			String externalGatewayRef,
			String failureReason
	) {}
}