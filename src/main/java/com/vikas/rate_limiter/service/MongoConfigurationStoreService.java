package com.vikas.rate_limiter.service;

import com.vikas.rate_limiter.RateLimitConfigEntity;
import com.vikas.rate_limiter.RateLimitConfigRepository;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

@Slf4j
@Service
@RequiredArgsConstructor
public class MongoConfigurationStoreService {

    private final RateLimitConfigRepository repository;

    private volatile Map<ConfigKey, Optional<RateLimitConfigEntity>> cache =
            new ConcurrentHashMap<>();

    public List<RateLimitConfigEntity> getAllConfigs() {
        return repository.findAll();
    }

    public RateLimitConfigEntity saveConfig(RateLimitConfigEntity config) {
        RateLimitConfigEntity saved = repository.save(config);
        cache.put(keyOf(saved), Optional.of(saved));
        return saved;
    }

    // NOTE: first check
    // public RateLimitConfigEntity getConfigByInfo() {
    // }

    public RateLimitConfigEntity getUserConfigWithApiKey(String api) {
        return repository.findById(api).orElse(null);
    }

    public Optional<RateLimitConfigEntity> getUserConfigWithIpAndEndpointAndUserTier(
            String ip, String endpoint, String userTier) {
        ConfigKey key = new ConfigKey(ip, endpoint, userTier);
        Optional<RateLimitConfigEntity> cached = cache.get(key);
        if (cached != null) {
            return cached;
        }
        Optional<RateLimitConfigEntity> loaded;
        try {
            loaded = repository.findByIpAndEndpointAndUserTier(ip, endpoint, userTier);
        } catch (Exception e) {
            // Keep serving the YAML fallback while Mongo is unavailable; refresh reloads later.
            log.warn("Config lookup failed for {}, using YAML fallback: {}", key, e.getMessage());
            loaded = Optional.empty();
        }
        cache.put(key, loaded);
        return loaded;
    }

    @EventListener(ApplicationReadyEvent.class)
    @Scheduled(fixedDelay = 30_000, initialDelay = 30_000)
    public void refreshCache() {
        try {
            Map<ConfigKey, Optional<RateLimitConfigEntity>> refreshed = new ConcurrentHashMap<>();
            for (RateLimitConfigEntity config : repository.findAll()) {
                refreshed.put(keyOf(config), Optional.of(config));
            }
            cache = refreshed;
            log.info("Refreshed rate-limit config cache with {} entries", refreshed.size());
        } catch (Exception e) {
            log.warn(
                    "Could not refresh rate-limit config cache, keeping existing entries: {}",
                    e.getMessage());
        }
    }

    private static ConfigKey keyOf(RateLimitConfigEntity config) {
        return new ConfigKey(config.getIp(), config.getEndpoint(), config.getUserTier());
    }

    private record ConfigKey(String ip, String endpoint, String userTier) {}
}
