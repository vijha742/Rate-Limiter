package com.vikas.rate_limiter;

import com.vikas.rate_limiter.algorithm.FixedCounterRateLimitAlgorithm;
import com.vikas.rate_limiter.algorithm.LeakyBucketRateLimitAlgorithm;
import com.vikas.rate_limiter.algorithm.ParameterSpec;
import com.vikas.rate_limiter.algorithm.RateLimitAlgorithm;
import com.vikas.rate_limiter.algorithm.SlidingWindowRateLimitAlgorithm;
import com.vikas.rate_limiter.algorithm.TokenBucketRateLimitAlgorithm;
import com.vikas.rate_limiter.dto.RateLimitDecision;
import com.vikas.rate_limiter.dto.RequestConfigDTO;
import com.vikas.rate_limiter.dto.RequestConfigDTO.Algorithm;
import com.vikas.rate_limiter.service.EndpointConfigService;
import com.vikas.rate_limiter.service.MongoConfigurationStoreService;
import com.vikas.rate_limiter.utils.RateLimiterProperties;
import com.vikas.rate_limiter.utils.RateLimiterProperties.EndpointConfig;
import com.vikas.rate_limiter.utils.RateLimiterProperties.UserTierConfig;

import lombok.Data;
import lombok.extern.slf4j.Slf4j;

import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

@Slf4j
@Data
@Component
public class RateLimitManager {

    // TODO (item 30): resolve the tier from the request once there is authentication.
    private static final String USER_TIER = "free";

    private final EndpointConfigService endpointService;
    private final MongoConfigurationStoreService configStore;
    private final FixedCounterRateLimitAlgorithm fixedWindowAlgo;
    private final TokenBucketRateLimitAlgorithm tokenBucketAlgo;
    private final SlidingWindowRateLimitAlgorithm slidingWindowAlgo;
    private final LeakyBucketRateLimitAlgorithm leakyBucketAlgo;
    private final RateLimiterProperties props;

    public RateLimitDecision evaluateRequest(String ip, String uri) {
        RateLimitDecision decision = new RateLimitDecision();
        RateLimitAlgorithm algo;
        Algorithm algorithm;
        Map<String, Integer> parameters;

        // Configs are served from the in-memory cache; null means use the YAML config.
        RateLimitConfigEntity config =
                configStore.getUserConfigWithIpAndEndpointAndUserTier(ip, uri, USER_TIER).orElse(null);
        if (config != null && isUsable(config.getAlgorithm(), config.getParameters())) {
            algorithm = config.getAlgorithm();
            parameters = config.getParameters();
        } else {
            if (config != null) {
                log.warn("Ignoring invalid stored config for ip={} uri={}", ip, uri);
            }
            // No stored config: the YAML endpoint/tier config is used, the global
            // fallback is the last step.
            EndpointConfig endpoint = endpointService.getEndpointConfig(uri);
            UserTierConfig tier =
                    endpoint == null || endpoint.getUserTiers() == null
                            ? null
                            : endpoint.getUserTiers().get(USER_TIER);
            if (tier != null) {
                algorithm = tier.getAlgorithm();
                parameters = tier.getParameters();
            } else if (endpoint != null) {
                algorithm = endpoint.getAlgorithm();
                parameters = endpoint.getParameters();
            } else {
                algorithm = props.getFallback().getAlgorithm();
                parameters = props.getFallback().getParameters();
            }
        }

        ParameterSpec.require(algorithm, parameters);
        algo = findAlgorithm(algorithm);
        List<Long> info = algo.acceptRequest(buildKey(ip, uri, algorithm), parameters);

        decision.setAllowed(info != null && !info.isEmpty() && info.get(0) == 1L);
        int max = getLimitFromParameters(algorithm, parameters);
        decision.setLimit(max);
        decision.setRemaining(computeRemaining(algorithm, max, info));
        decision.setResetOn(computeResetOn(algorithm, info));
        return decision;
    }

    private boolean isUsable(Algorithm algorithm, Map<String, Integer> parameters) {
        return ParameterSpec.validate(algorithm, parameters).isEmpty();
    }

    private String buildKey(String ip, String uri, Algorithm algorithm) {
        String prefix = "rate-limit";
        if (props != null
                && props.getRedis() != null
                && props.getRedis().getKeyPrefix() != null
                && !props.getRedis().getKeyPrefix().isBlank()) {
            prefix = props.getRedis().getKeyPrefix();
        }
        return String.format("%s:%s:%s:%s", prefix, algorithm.name(), ip, uri);
    }

    private int getLimitFromParameters(Algorithm algorithm, Map<String, Integer> parameters) {
        if (parameters == null) {
            return 0;
        }
        if (algorithm == Algorithm.TOKEN_BUCKET || algorithm == Algorithm.LEAKY_BUCKET) {
            return parameters.getOrDefault("capacity", 0);
        }
        return parameters.getOrDefault("maxRequests", 0);
    }

    private int computeRemaining(Algorithm algorithm, int limit, List<Long> info) {
        if (info == null || info.size() < 2) {
            return 0;
        }
        long value = info.get(1) == null ? 0L : info.get(1);
        if (algorithm == Algorithm.FIXED_WINDOW) {
            return Math.max(0, limit - (int) value);
        }
        if (algorithm == Algorithm.SLIDING_WINDOW) {
            return Math.max(0, limit - (int) value);
        }
        return Math.max(0, (int) value);
    }

    private long computeResetOn(Algorithm algorithm, List<Long> info) {
        if (algorithm == Algorithm.FIXED_WINDOW && info != null && info.size() >= 3) {
            long ttlSeconds = info.get(2) == null ? 0L : info.get(2);
            return System.currentTimeMillis() + (ttlSeconds * 1000);
        }
        if (algorithm == Algorithm.SLIDING_WINDOW && info != null && info.size() >= 3) {
            long windowMs = info.get(2) == null ? 0L : info.get(2);
            return System.currentTimeMillis() + windowMs;
        }
        if ((algorithm == Algorithm.TOKEN_BUCKET || algorithm == Algorithm.LEAKY_BUCKET)
                && info != null
                && info.size() >= 3) {
            long ttlMs = info.get(2) == null ? 0L : info.get(2);
            return System.currentTimeMillis() + ttlMs;
        }
        return System.currentTimeMillis();
    }

    public RateLimitAlgorithm findAlgorithm(RequestConfigDTO.Algorithm algorithm) {
        RateLimitAlgorithm algo =
                switch (algorithm) {
                    case Algorithm.TOKEN_BUCKET -> this.tokenBucketAlgo;
                    case Algorithm.FIXED_WINDOW -> this.fixedWindowAlgo;
                    case Algorithm.LEAKY_BUCKET -> this.leakyBucketAlgo;
                    case Algorithm.SLIDING_WINDOW -> this.slidingWindowAlgo;
                    default -> null;
                };
        return algo;
    }
}
