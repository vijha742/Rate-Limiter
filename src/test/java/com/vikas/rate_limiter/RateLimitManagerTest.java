package com.vikas.rate_limiter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.vikas.rate_limiter.algorithm.FixedCounterRateLimitAlgorithm;
import com.vikas.rate_limiter.algorithm.LeakyBucketRateLimitAlgorithm;
import com.vikas.rate_limiter.algorithm.SlidingWindowRateLimitAlgorithm;
import com.vikas.rate_limiter.algorithm.TokenBucketRateLimitAlgorithm;
import com.vikas.rate_limiter.dto.RateLimitDecision;
import com.vikas.rate_limiter.dto.RequestConfigDTO.Algorithm;
import com.vikas.rate_limiter.service.EndpointConfigService;
import com.vikas.rate_limiter.service.MongoConfigurationStoreService;
import com.vikas.rate_limiter.utils.RateLimiterProperties;
import com.vikas.rate_limiter.utils.RateLimiterProperties.EndpointConfig;
import com.vikas.rate_limiter.utils.RateLimiterProperties.UserTierConfig;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

class RateLimitManagerTest {

    private EndpointConfigService endpointService;
    private MongoConfigurationStoreService configStore;
    private TokenBucketRateLimitAlgorithm tokenBucketAlgo;
    private RateLimitManager manager;

    @BeforeEach
    void setUp() {
        endpointService = mock(EndpointConfigService.class);
        configStore = mock(MongoConfigurationStoreService.class);
        tokenBucketAlgo = mock(TokenBucketRateLimitAlgorithm.class);

        RateLimiterProperties props = new RateLimiterProperties();
        props.setFallback(config(Algorithm.TOKEN_BUCKET, Map.of("capacity", 5, "refillRate", 1)));

        manager =
                new RateLimitManager(
                        endpointService,
                        configStore,
                        mock(FixedCounterRateLimitAlgorithm.class),
                        tokenBucketAlgo,
                        mock(SlidingWindowRateLimitAlgorithm.class),
                        mock(LeakyBucketRateLimitAlgorithm.class),
                        props);
    }

    @Test
    void theYamlEndpointConfigIsUsedWhenMongoHasNoMatch() {
        when(configStore.getUserConfigWithIpAndEndpointAndUserTier(anyString(), anyString(), anyString()))
                .thenReturn(Optional.empty());
        when(endpointService.getEndpointConfig("/api/test"))
                .thenReturn(endpointConfig(Algorithm.TOKEN_BUCKET, Map.of("capacity", 1, "refillRate", 0)));
        when(tokenBucketAlgo.acceptRequest(anyString(), any())).thenReturn(List.of(0L, 0L));

        RateLimitDecision decision = manager.evaluateRequest("1.2.3.4", "/api/test");

        assertThat(decision.isAllowed()).isFalse();
        assertThat(decision.getLimit()).isEqualTo(1);
    }

    @Test
    void theGlobalFallbackIsUsedWhenNoEndpointMatches() {
        when(configStore.getUserConfigWithIpAndEndpointAndUserTier(anyString(), anyString(), anyString()))
                .thenReturn(Optional.empty());
        when(endpointService.getEndpointConfig("/unknown")).thenReturn(null);
        when(tokenBucketAlgo.acceptRequest(anyString(), any())).thenReturn(List.of(1L, 4L));

        RateLimitDecision decision = manager.evaluateRequest("1.2.3.4", "/unknown");

        assertThat(decision.isAllowed()).isTrue();
        assertThat(decision.getLimit()).isEqualTo(5);
    }

    @Test
    void anInvalidStoredConfigIsIgnoredInsteadOfBreakingEveryRequest() {
        RateLimitConfigEntity broken = new RateLimitConfigEntity();
        broken.setAlgorithm(Algorithm.LEAKY_BUCKET);
        broken.setParameters(Map.of("leakRate", 5));
        when(configStore.getUserConfigWithIpAndEndpointAndUserTier(anyString(), anyString(), anyString()))
                .thenReturn(Optional.of(broken));
        when(endpointService.getEndpointConfig("/api/test"))
                .thenReturn(endpointConfig(Algorithm.TOKEN_BUCKET, Map.of("capacity", 1, "refillRate", 0)));
        when(tokenBucketAlgo.acceptRequest(anyString(), any())).thenReturn(List.of(1L, 0L));

        RateLimitDecision decision = manager.evaluateRequest("1.2.3.4", "/api/test");

        assertThat(decision.isAllowed()).isTrue();
        assertThat(decision.getLimit()).isEqualTo(1);
    }

    @Test
    void theRedisKeyContainsTheAlgorithm() {
        when(configStore.getUserConfigWithIpAndEndpointAndUserTier(anyString(), anyString(), anyString()))
                .thenReturn(Optional.empty());
        when(endpointService.getEndpointConfig("/api/test"))
                .thenReturn(endpointConfig(Algorithm.TOKEN_BUCKET, Map.of("capacity", 1, "refillRate", 0)));
        when(tokenBucketAlgo.acceptRequest(anyString(), any())).thenReturn(List.of(1L, 0L));

        manager.evaluateRequest("1.2.3.4", "/api/test");

        org.mockito.ArgumentCaptor<String> key = org.mockito.ArgumentCaptor.forClass(String.class);
        org.mockito.Mockito.verify(tokenBucketAlgo).acceptRequest(key.capture(), any());
        assertThat(key.getValue()).contains("TOKEN_BUCKET").contains("1.2.3.4").contains("/api/test");
    }

    @Test
    void findAlgorithmRejectsNull() {
        assertThatThrownBy(() -> manager.findAlgorithm(null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("null");
    }

    private static EndpointConfig endpointConfig(
            Algorithm algorithm, Map<String, Integer> parameters) {
        EndpointConfig endpoint = new EndpointConfig();
        endpoint.setPath("/api/test");
        endpoint.setAlgorithm(algorithm);
        endpoint.setParameters(parameters);
        Map<String, UserTierConfig> tiers = new HashMap<>();
        tiers.put("free", tierConfig(algorithm, parameters));
        endpoint.setUserTiers(tiers);
        return endpoint;
    }

    private static UserTierConfig tierConfig(
            Algorithm algorithm, Map<String, Integer> parameters) {
        UserTierConfig tier = new UserTierConfig();
        tier.setAlgorithm(algorithm);
        tier.setParameters(parameters);
        return tier;
    }

    private static RateLimiterProperties.Fallback config(
            Algorithm algorithm, Map<String, Integer> parameters) {
        RateLimiterProperties.Fallback fallback = new RateLimiterProperties.Fallback();
        fallback.setAlgorithm(algorithm);
        fallback.setParameters(parameters);
        return fallback;
    }
}
