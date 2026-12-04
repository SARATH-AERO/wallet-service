package com.fintech.walletservice.wallet.internal;

import com.fintech.walletservice.common.cache.RedisCacheConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

@Component
public class WalletCacheEvictionListener {

	private static final Logger log = LoggerFactory.getLogger(WalletCacheEvictionListener.class);

	private final CacheManager cacheManager;

	public WalletCacheEvictionListener(CacheManager cacheManager) {
		this.cacheManager = cacheManager;
	}

	@TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
	public void onWalletBalanceChanged(WalletBalanceChangedEvent event) {
		try {
			Cache userWalletsCache = cacheManager.getCache(RedisCacheConfig.USER_WALLETS_CACHE);
			if (userWalletsCache != null) {
				userWalletsCache.evict(event.userId());
			}

			Cache walletByCurrencyCache = cacheManager.getCache(RedisCacheConfig.USER_WALLET_CURRENCY_CACHE);
			if (walletByCurrencyCache != null && event.currency() != null) {
				walletByCurrencyCache.evict(event.userId() + ":" + event.currency().toUpperCase().trim());
			}
		} catch (RuntimeException ex) {
			log.warn("Fail-open: failed to evict wallet cache for userId={}, currency={}",
					event.userId(), event.currency(), ex);
		}
	}
}