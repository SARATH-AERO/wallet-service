package com.fintech.walletservice.common.exception;

public class TransactionNotReadyException extends RuntimeException {
	public TransactionNotReadyException(String message) {
		super(message);
	}
}