package com.fintech.wallet_service.common.exception;

public class AccountBlockedException extends RuntimeException {
	public AccountBlockedException( String message ) {
		super( message );
	}
}
