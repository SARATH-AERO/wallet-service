package com.fintech.walletservice.common.exception;

public class InvalidTransactionStateException extends RuntimeException {
	public InvalidTransactionStateException(String message) {
		super(message);
	}
}