package com.fintech.walletservice.transaction.internal;

import com.fintech.walletservice.common.exception.ResourceNotFoundException;
import com.fintech.walletservice.transaction.api.dto.GatewayWebhookRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class GatewayWebhookService {

	private final TransactionRepository transactionRepository;
	private final AddMoneyService addMoneyService;
	private final WithdrawalService withdrawalService;

	public GatewayWebhookService(
			TransactionRepository transactionRepository,
			AddMoneyService addMoneyService,
			WithdrawalService withdrawalService
	) {
		this.transactionRepository = transactionRepository;
		this.addMoneyService = addMoneyService;
		this.withdrawalService = withdrawalService;
	}

	@Transactional
	public void handleWebhook(GatewayWebhookRequest request) {
		Transaction txn = transactionRepository.findByExternalGatewayRefForUpdate(request.externalGatewayRef())
				.orElseThrow(() -> new ResourceNotFoundException(
						"Transaction not found for gateway ref: " + request.externalGatewayRef()
				));

		switch (txn.getType()) {
		case ADD_MONEY -> addMoneyService.processGatewayCallback(txn, request);
		case WITHDRAWAL -> withdrawalService.processGatewayCallback(txn, request);
		default -> throw new IllegalStateException("Unsupported webhook transaction type: " + txn.getType());
		}
	}
}