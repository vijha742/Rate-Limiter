package com.vikas.rate_limiter.utils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import jakarta.servlet.http.HttpServletRequest;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

class IpUtilTest {

    private IpUtil ipUtil;

    @BeforeEach
    void setUp() {
        RateLimiterProperties properties = new RateLimiterProperties();
        RateLimiterProperties.Security security = new RateLimiterProperties.Security();
        security.setEnabled(true);
        security.setLogSuspicious(false);
        security.setTrustedProxies(
                List.of("127.0.0.1", "10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16"));
        properties.setSecurity(security);
        ipUtil = new IpUtil(properties);
    }

    @Test
    void ipv4MappedIpv6IsInTheSameRangeAsTheIpv4Address() {
        assertThat(ipUtil.isIpInRange("::ffff:127.0.0.1", "127.0.0.1")).isTrue();
    }

    @Test
    void addressesOfDifferentFamiliesAreNeverInTheSameRange() {
        assertThat(ipUtil.isIpInRange("::1", "127.0.0.1")).isFalse();
    }

    @Test
    void cidrRangesAreMatched() {
        assertThat(ipUtil.isIpInRange("10.1.2.3", "10.0.0.0/8")).isTrue();
        assertThat(ipUtil.isIpInRange("11.1.2.3", "10.0.0.0/8")).isFalse();
    }

    @Test
    void theClientCannotSpoofItsIpWithTheFirstForwardedForEntry() {
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getRemoteAddr()).thenReturn("127.0.0.1");
        when(request.getHeader("X-Forwarded-For")).thenReturn("9.9.9.9, 203.0.113.5");

        assertThat(ipUtil.getUserIp(request)).isEqualTo("203.0.113.5");
    }

    @Test
    void rotatingForwardedForHeadersStillShareOneBucket() {
        HttpServletRequest first = mock(HttpServletRequest.class);
        when(first.getRemoteAddr()).thenReturn("127.0.0.1");
        when(first.getHeader("X-Forwarded-For")).thenReturn("9.9.9.9, 203.0.113.5");

        HttpServletRequest second = mock(HttpServletRequest.class);
        when(second.getRemoteAddr()).thenReturn("127.0.0.1");
        when(second.getHeader("X-Forwarded-For")).thenReturn("8.8.8.8, 203.0.113.5");

        assertThat(ipUtil.getUserIp(first)).isEqualTo(ipUtil.getUserIp(second));
    }

    @Test
    void theHeaderIsIgnoredWhenTheRequestDoesNotComeFromATrustedProxy() {
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getRemoteAddr()).thenReturn("203.0.113.9");
        when(request.getHeader("X-Forwarded-For")).thenReturn("9.9.9.9");

        assertThat(ipUtil.getUserIp(request)).isEqualTo("203.0.113.9");
    }
}
