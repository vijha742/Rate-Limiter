package com.vikas.rate_limiter.controllers;

import com.vikas.rate_limiter.RateLimitConfigEntity;
import com.vikas.rate_limiter.algorithm.ParameterSpec;
import com.vikas.rate_limiter.dto.RequestConfigDTO;
import com.vikas.rate_limiter.service.MongoConfigurationStoreService;
import com.vikas.rate_limiter.utils.IpUtil;

import io.micrometer.core.instrument.MeterRegistry;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;

import lombok.RequiredArgsConstructor;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDateTime;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api")
public class TestController {

    private static final String USER_TIER = "free";

    private final MongoConfigurationStoreService mongoConfigStore;
    private final MeterRegistry registery;
    private final IpUtil ipUtility;

    @GetMapping("/test")
    public String getGreets() {
        return "Hello Vikas Jha...!";
    }

    @GetMapping("/test/v2")
    public String getGreetings() {
        return "Hello Hero...!";
    }

    @PostMapping("/config")
    public boolean createConfig(
            @Valid @RequestBody RequestConfigDTO reqConfig, HttpServletRequest req) {
        ParameterSpec.require(reqConfig.getAlgo(), reqConfig.getParameters());

        RateLimitConfigEntity config = new RateLimitConfigEntity();
        config.setIp(reqConfig.getIp() != null ? reqConfig.getIp() : ipUtility.getUserIp(req));
        config.setEndpoint(
                reqConfig.getEndpoint() != null ? reqConfig.getEndpoint() : req.getRequestURI());
        config.setUserTier(USER_TIER);
        config.setMethod(reqConfig.getMethod() != null ? reqConfig.getMethod().name() : null);
        config.setAlgorithm(reqConfig.getAlgo());
        config.setParameters(reqConfig.getParameters());
        config.setCreatedAt(LocalDateTime.now());
        config.setLastAccessedAt(LocalDateTime.now());
        config.setAccessCount(1);
        mongoConfigStore.saveConfig(config);
        return true;
    }

    @PostMapping("/config/v2")
    public boolean createConfigV2(
            @Valid @RequestBody RateLimitConfigEntity config, HttpServletRequest req) {
        ParameterSpec.require(config.getAlgorithm(), config.getParameters());

        if (config.getEndpoint() == null) {
            config.setEndpoint(req.getRequestURI());
        }
        if (config.getUserTier() == null) {
            config.setUserTier(USER_TIER);
        }
        config.setCreatedAt(LocalDateTime.now());
        config.setLastAccessedAt(LocalDateTime.now());
        config.setAccessCount(1);
        mongoConfigStore.saveConfig(config);
        return true;
    }
}
