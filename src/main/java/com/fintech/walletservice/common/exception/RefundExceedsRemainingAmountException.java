package com.fintech.walletservice.common.exception;

public class RefundExceedsRemainingAmountException extends RuntimeException {
	public RefundExceedsRemainingAmountException(String message) {
		super(message);
	}
}