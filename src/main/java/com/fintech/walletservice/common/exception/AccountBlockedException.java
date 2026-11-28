package com.fintech.walletservice.common.exception;

public class AccountBlockedException extends RuntimeException {
	public AccountBlockedException( String message ) {
		super( message );
	}
}
