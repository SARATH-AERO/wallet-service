package com.fintech.walletservice.common.cache;

import com.fintech.walletservice.wallet.api.dto.WalletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cache.Cache;
import org.springframework.cache.annotation.CachingConfigurer;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.cache.interceptor.CacheErrorHandler;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.cache.RedisCacheConfiguration;
import org.springframework.data.redis.cache.RedisCacheManager;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.serializer.RedisSerializationContext;
import org.springframework.data.redis.serializer.RedisSerializer;
import org.springframework.data.redis.serializer.SerializationException;
import org.springframework.data.redis.serializer.StringRedisSerializer;
import tools.jackson.databind.JavaType;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.util.List;
import java.util.Map;

@Configuration
@EnableCaching
public class RedisCacheConfig implements CachingConfigurer {

	public static final String USER_WALLETS_CACHE = "wallet:by-user";
	public static final String USER_WALLET_CURRENCY_CACHE = "wallet:by-user-currency";

	private static final Logger log = LoggerFactory.getLogger(RedisCacheConfig.class);
	private static final Duration CACHE_TTL = Duration.ofSeconds(60);

	@Bean
	public RedisCacheManager cacheManager(
			RedisConnectionFactory connectionFactory,
			ObjectMapper objectMapper
	) {
		JavaType walletResponseType = objectMapper.constructType(WalletResponse.class);
		JavaType walletListType = objectMapper.getTypeFactory()
				.constructCollectionType(List.class, WalletResponse.class);

		RedisCacheConfiguration baseConfig = RedisCacheConfiguration.defaultCacheConfig()
				.entryTtl(CACHE_TTL)
				.disableCachingNullValues()
				.serializeKeysWith(RedisSerializationContext.SerializationPair.fromSerializer(new StringRedisSerializer()));

		RedisCacheConfiguration singleWalletConfig = baseConfig.serializeValuesWith(
				RedisSerializationContext.SerializationPair.fromSerializer(
						new TypedJsonRedisSerializer<>(objectMapper, walletResponseType)
				)
		);

		RedisCacheConfiguration walletListConfig = baseConfig.serializeValuesWith(
				RedisSerializationContext.SerializationPair.fromSerializer(
						new TypedJsonRedisSerializer<>(objectMapper, walletListType)
				)
		);

		return RedisCacheManager.builder(connectionFactory)
				.cacheDefaults(singleWalletConfig)
				.withInitialCacheConfigurations(Map.of(
						USER_WALLETS_CACHE, walletListConfig,
						USER_WALLET_CURRENCY_CACHE, singleWalletConfig
				))
				.build();
	}

	/**
	 * Fail-open CacheErrorHandler: if Redis is unreachable or times out, log a warning
	 * and transparently fall back to MySQL without failing the API call.
	 */
	@Override
	public CacheErrorHandler errorHandler() {
		return new CacheErrorHandler() {
			@Override
			public void handleCacheGetError(RuntimeException ex, Cache cache, Object key) {
				log.warn("Fail-open Redis GET error on cache={}, key={}: {}", cache.getName(), key, ex.getMessage());
			}

			@Override
			public void handleCachePutError(RuntimeException ex, Cache cache, Object key, Object value) {
				log.warn("Fail-open Redis PUT error on cache={}, key={}: {}", cache.getName(), key, ex.getMessage());
			}

			@Override
			public void handleCacheEvictError(RuntimeException ex, Cache cache, Object key) {
				log.warn("Fail-open Redis EVICT error on cache={}, key={}: {}", cache.getName(), key, ex.getMessage());
			}

			@Override
			public void handleCacheClearError(RuntimeException ex, Cache cache) {
				log.warn("Fail-open Redis CLEAR error on cache={}: {}", cache.getName(), ex.getMessage());
			}
		};
	}

	private static final class TypedJsonRedisSerializer<T> implements RedisSerializer<T> {

		private final ObjectMapper objectMapper;
		private final JavaType targetType;

		private TypedJsonRedisSerializer(ObjectMapper objectMapper, JavaType targetType) {
			this.objectMapper = objectMapper;
			this.targetType = targetType;
		}

		@Override
		public byte[] serialize(T value) throws SerializationException {
			if (value == null) {
				return new byte[0];
			}
			try {
				return objectMapper.writeValueAsBytes(value);
			} catch (Exception ex) {
				throw new SerializationException("Failed to serialize cache value to JSON", ex);
			}
		}

		@Override
		public T deserialize(byte[] bytes) throws SerializationException {
			if (bytes == null || bytes.length == 0) {
				return null;
			}
			try {
				return objectMapper.readValue(bytes, targetType);
			} catch (Exception ex) {
				throw new SerializationException("Failed to deserialize cache value from JSON", ex);
			}
		}
	}
}