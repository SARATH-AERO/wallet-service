package com.fintech.walletservice.idempotency.internal;

import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

@Component
public class IdempotencyCleanupJob {

	private static final Logger log = LoggerFactory.getLogger(IdempotencyCleanupJob.class);
	private static final int BATCH_SIZE = 500;

	private final IdempotencyRepository idempotencyRepository;
	private final TransactionTemplate transactionTemplate;

	public IdempotencyCleanupJob(
			IdempotencyRepository idempotencyRepository,
			TransactionTemplate transactionTemplate
	) {
		this.idempotencyRepository = idempotencyRepository;
		this.transactionTemplate = transactionTemplate;
	}

	@Scheduled(
			initialDelayString = "${app.idempotency.cleanup-initial-delay-ms:60000}",
			fixedDelayString = "${app.idempotency.cleanup-fixed-delay-ms:3600000}"
	)
	@SchedulerLock(
			name = "purgeExpiredIdempotencyKeys",
			lockAtLeastFor = "PT10S",
			lockAtMostFor = "PT5M"
	)
	public void purgeExpiredKeys() {
		int totalDeleted = 0;
		int deletedInBatch;
		do {
			Integer count = transactionTemplate.execute(status -> idempotencyRepository.deleteExpiredBatch(BATCH_SIZE));
			deletedInBatch = (count != null) ? count : 0;
			totalDeleted += deletedInBatch;
		} while (deletedInBatch == BATCH_SIZE);

		if (totalDeleted > 0) {
			log.info("Purged {} expired idempotency key(s)", totalDeleted);
		}
	}
}