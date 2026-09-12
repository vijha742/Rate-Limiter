package com.vikas.rate_limiter.controllers;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.vikas.rate_limiter.RateLimitConfigEntity;
import com.vikas.rate_limiter.algorithm.ParameterSpec;
import com.vikas.rate_limiter.dto.RequestConfigDTO;
import com.vikas.rate_limiter.errorHandler.ErrorResponse;
import com.vikas.rate_limiter.service.MongoConfigurationStoreService;
import com.vikas.rate_limiter.utils.IpUtil;
import com.vikas.rate_limiter.utils.RateLimiterProperties;

import io.micrometer.core.instrument.MeterRegistry;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;

import lombok.RequiredArgsConstructor;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDateTime;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api")
public class TestController {

    private static final String API_KEY_HEADER = "X-API-Key";
    private static final String USER_TIER = "free";

    private final MongoConfigurationStoreService mongoConfigStore;
    private final MeterRegistry registery;
    private final IpUtil ipUtility;
    private final RateLimiterProperties props;

    @GetMapping("/test")
    public String getGreets() {
        return "Hello Vikas Jha...!";
    }

    @GetMapping("/test/v2")
    public String getGreetings() {
        return "Hello Hero...!";
    }

    @PostMapping("/config")
    public ResponseEntity<?> createConfig(
            @Valid @RequestBody RequestConfigDTO reqConfig, HttpServletRequest req) {
        if (!isAuthorized(req)) {
            return unauthorized();
        }
        ParameterSpec.require(reqConfig.getAlgo(), reqConfig.getParameters());

        RateLimitConfigEntity config = new RateLimitConfigEntity();
        // The body may not set the limit of another client.
        config.setIp(ipUtility.getUserIp(req));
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
        return ResponseEntity.ok(true);
    }

    @PostMapping("/config/v2")
    public ResponseEntity<?> createConfigV2(
            @Valid @RequestBody RateLimitConfigEntity config, HttpServletRequest req) {
        if (!isAuthorized(req)) {
            return unauthorized();
        }
        ParameterSpec.require(config.getAlgorithm(), config.getParameters());

        // The body may not set the limit of another client.
        config.setIp(ipUtility.getUserIp(req));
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
        return ResponseEntity.ok(true);
    }

    private boolean isAuthorized(HttpServletRequest req) {
        String expected =
                props.getSecurity() == null ? null : props.getSecurity().getApiKey();
        String provided = req.getHeader(API_KEY_HEADER);
        if (expected == null || expected.isBlank() || provided == null) {
            return false;
        }
        return MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8), provided.getBytes(StandardCharsets.UTF_8));
    }

    private ResponseEntity<?> unauthorized() {
        ErrorResponse response = new ErrorResponse();
        response.setErrorCode(HttpStatus.UNAUTHORIZED);
        response.setErrorType("UNAUTHORIZED");
        response.setTimestamp(LocalDateTime.now().toString());
        response.setErrorMessage("A valid " + API_KEY_HEADER + " header is required.");
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                .contentType(MediaType.APPLICATION_JSON)
                .body(toJson(response));
    }

    private String toJson(ErrorResponse response) {
        try {
            return new ObjectMapper().writeValueAsString(response);
        } catch (Exception e) {
            return "{\"errorMessage\":\"Unauthorized\"}";
        }
    }
}
