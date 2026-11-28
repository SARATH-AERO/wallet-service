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

	public record GatewayInitResult(
			boolean accepted,
			String externalGatewayRef,
			String failureReason
	) {}
}