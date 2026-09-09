package com.vikas.rate_limiter.service;

import com.vikas.rate_limiter.RateLimitConfigEntity;
import com.vikas.rate_limiter.RateLimitConfigRepository;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

@Slf4j
@Service
@RequiredArgsConstructor
public class MongoConfigurationStoreService {

    private final RateLimitConfigRepository repository;

    // In-memory copy of every config: the request path never hits Mongo.
    private final AtomicReference<Map<ConfigKey, RateLimitConfigEntity>> cache =
            new AtomicReference<>(Collections.emptyMap());

    public List<RateLimitConfigEntity> getAllConfigs() {
        return repository.findAll();
    }

    public RateLimitConfigEntity saveConfig(RateLimitConfigEntity config) {
        if (config.getId() == null) {
            config.setId(findExistingId(config));
        }
        RateLimitConfigEntity saved = repository.save(config);
        Map<ConfigKey, RateLimitConfigEntity> next = new HashMap<>(cache.get());
        next.put(keyOf(saved), saved);
        cache.set(Collections.unmodifiableMap(next));
        return saved;
    }

    /** Reuse the id of an existing config for the same (ip, endpoint, tier) so a save updates it. */
    private String findExistingId(RateLimitConfigEntity config) {
        try {
            return repository
                    .findByIpAndEndpointAndUserTier(
                            config.getIp(), config.getEndpoint(), config.getUserTier())
                    .map(RateLimitConfigEntity::getId)
                    .orElse(null);
        } catch (RuntimeException e) {
            log.warn("Could not look up the existing config, saving it as a new one: {}", e.getMessage());
            return null;
        }
    }

    public Optional<RateLimitConfigEntity> getUserConfigWithIpAndEndpointAndUserTier(
            String ip, String endpoint, String userTier) {
        return Optional.ofNullable(cache.get().get(new ConfigKey(ip, endpoint, userTier)));
    }

    @EventListener(ApplicationReadyEvent.class)
    @Scheduled(fixedDelay = 30_000, initialDelay = 30_000)
    public void refreshCache() {
        try {
            Map<ConfigKey, RateLimitConfigEntity> refreshed = new HashMap<>();
            for (RateLimitConfigEntity config : repository.findAll()) {
                refreshed.merge(keyOf(config), config, MongoConfigurationStoreService::newer);
            }
            cache.set(Collections.unmodifiableMap(refreshed));
            log.info("Refreshed rate-limit config cache with {} entries", refreshed.size());
        } catch (Exception e) {
            // Mongo is down: keep serving the last known configs (and the YAML fallback).
            log.warn(
                    "Could not refresh rate-limit config cache, keeping existing entries: {}",
                    e.getMessage());
        }
    }

    private static ConfigKey keyOf(RateLimitConfigEntity config) {
        return new ConfigKey(config.getIp(), config.getEndpoint(), config.getUserTier());
    }

    /** Keeps the most recently created config when the same key exists more than once. */
    private static RateLimitConfigEntity newer(
            RateLimitConfigEntity a, RateLimitConfigEntity b) {
        if (a.getCreatedAt() == null) {
            return b;
        }
        if (b.getCreatedAt() == null) {
            return a;
        }
        return b.getCreatedAt().isAfter(a.getCreatedAt()) ? b : a;
    }

    private record ConfigKey(String ip, String endpoint, String userTier) {}
}
