package com.vikas.rate_limiter.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.vikas.rate_limiter.RateLimitConfigEntity;
import com.vikas.rate_limiter.RateLimitConfigRepository;
import com.vikas.rate_limiter.dto.RequestConfigDTO.Algorithm;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;

class MongoConfigurationStoreServiceTest {

    private RateLimitConfigRepository repository;
    private MongoConfigurationStoreService service;

    @BeforeEach
    void setUp() {
        repository = mock(RateLimitConfigRepository.class);
        service = new MongoConfigurationStoreService(repository);
    }

    @Test
    void lookupUsesCacheLoadedAtStartup() {
        RateLimitConfigEntity config = config("1.2.3.4", "/api/test", "free", 10);
        when(repository.findAll()).thenReturn(List.of(config));

        service.refreshCache();

        assertThat(service.getUserConfigWithIpAndEndpointAndUserTier("1.2.3.4", "/api/test", "free"))
                .contains(config);
        verify(repository, never())
                .findByIpAndEndpointAndUserTier("1.2.3.4", "/api/test", "free");
    }

    @Test
    void saveUpdatesCacheWithoutAnotherLookup() {
        RateLimitConfigEntity config = config("1.2.3.4", "/api/test", "free", 10);
        when(repository.save(config)).thenReturn(config);
        when(repository.findByIpAndEndpointAndUserTier("1.2.3.4", "/api/test", "free"))
                .thenReturn(Optional.empty());

        service.saveConfig(config);

        assertThat(service.getUserConfigWithIpAndEndpointAndUserTier("1.2.3.4", "/api/test", "free"))
                .contains(config);
        verify(repository, times(1))
                .findByIpAndEndpointAndUserTier("1.2.3.4", "/api/test", "free");
    }

    @Test
    void saveReusesTheIdOfAnExistingConfig() {
        RateLimitConfigEntity existing = config("1.2.3.4", "/api/test", "free", 10);
        existing.setId("abc");
        RateLimitConfigEntity updated = config("1.2.3.4", "/api/test", "free", 20);
        when(repository.findByIpAndEndpointAndUserTier("1.2.3.4", "/api/test", "free"))
                .thenReturn(Optional.of(existing));
        when(repository.save(updated)).thenAnswer(invocation -> invocation.getArgument(0));

        service.saveConfig(updated);

        assertThat(updated.getId()).isEqualTo("abc");
    }

    @Test
    void lookupNeverTouchesMongo() {
        assertThat(service.getUserConfigWithIpAndEndpointAndUserTier("1.2.3.4", "/api/test", "free"))
                .isEmpty();
        assertThat(service.getUserConfigWithIpAndEndpointAndUserTier("1.2.3.4", "/api/test", "free"))
                .isEmpty();

        verify(repository, never())
                .findByIpAndEndpointAndUserTier("1.2.3.4", "/api/test", "free");
    }

    @Test
    void failedRefreshKeepsExistingCache() {
        RateLimitConfigEntity config = config("1.2.3.4", "/api/test", "free", 10);
        when(repository.findAll())
                .thenReturn(List.of(config))
                .thenThrow(new RuntimeException("mongo down"));

        service.refreshCache();
        service.refreshCache();

        assertThat(service.getUserConfigWithIpAndEndpointAndUserTier("1.2.3.4", "/api/test", "free"))
                .contains(config);
    }

    @Test
    void failedRefreshLeavesTheCacheEmptySoTheYamlFallbackIsUsed() {
        when(repository.findAll()).thenThrow(new RuntimeException("mongo down"));

        service.refreshCache();

        assertThat(service.getUserConfigWithIpAndEndpointAndUserTier("1.2.3.4", "/api/test", "free"))
                .isEmpty();
    }

    private static RateLimitConfigEntity config(
            String ip, String endpoint, String tier, int capacity) {
        RateLimitConfigEntity config = new RateLimitConfigEntity();
        config.setIp(ip);
        config.setEndpoint(endpoint);
        config.setUserTier(tier);
        config.setAlgorithm(Algorithm.TOKEN_BUCKET);
        config.setParameters(Map.of("capacity", capacity, "refillRate", 1));
        return config;
    }
}
