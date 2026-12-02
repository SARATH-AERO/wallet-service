package com.fintech.walletservice.common.exception;

public class InvalidMerchantStateException extends RuntimeException {
	public InvalidMerchantStateException(String message) {
		super(message);
	}
}