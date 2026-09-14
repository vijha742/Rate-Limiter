package com.vikas.rate_limiter.service;

import com.vikas.rate_limiter.utils.RateLimiterProperties;
import com.vikas.rate_limiter.utils.RateLimiterProperties.EndpointConfig;

import org.springframework.stereotype.Service;
import org.springframework.util.AntPathMatcher;

import java.util.List;

@Service
public class EndpointConfigService {

    private List<EndpointConfig> endpointConfigs;
    private final AntPathMatcher uriMatcher = new AntPathMatcher();

    public EndpointConfigService(RateLimiterProperties properties) {
        this.endpointConfigs = properties.getEndpoints();
    }

    public EndpointConfig getEndpointConfig(String uri) {
        if (endpointConfigs == null || uri == null) {
            return null;
        }
        for (EndpointConfig config : endpointConfigs) {
            if (config.getPath() != null && uriMatcher.match(config.getPath(), uri)) {
                return config;
            }
        }
        return null;
    }

    /** The configured path pattern for the URI, or null when no endpoint matches. */
    public String getEndpointPath(String uri) {
        EndpointConfig config = getEndpointConfig(uri);
        return config == null ? null : config.getPath();
    }
}
