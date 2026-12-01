package com.vikas.rate_limiter.utils;

import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Arrays;
import java.util.List;

@Component
public class IpUtil {

    private static final Logger logger = LoggerFactory.getLogger(IpUtil.class);

    private static final String[] PROXY_HEADERS = {
        "X-Forwarded-For",
        "X-Real-IP",
        "CF-Connecting-IP"
    };

    private final RateLimiterProperties properties;

    public IpUtil(RateLimiterProperties properties) {
        this.properties = properties;
    }

    public String getUserIp(HttpServletRequest req) {
        if (!isSecurityEnabled()) {
            return req.getRemoteAddr();
        }

        String remoteAddr = req.getRemoteAddr();
        
        if (!isTrustedProxy(remoteAddr)) {
            if (shouldLogSuspicious()) {
                logger.warn("Request not from trusted proxy. Using remote address: {}", remoteAddr);
            }
            return remoteAddr;
        }

        for (String header : PROXY_HEADERS) {
            String val = req.getHeader(header);
            if (val != null && !val.isEmpty() && !"unknown".equalsIgnoreCase(val)) {
                String[] ips = val.split(",");
                String leftmost = null;

                // Walk the list from the right: the first address that is not a trusted
                // proxy is the one the closest trusted proxy saw. The first entry is the
                // one the client wrote, so it can never be trusted on its own.
                for (int i = ips.length - 1; i >= 0; i--) {
                    String candidate = ips[i].trim();

                    if (!isValidIpFormat(candidate)) {
                        if (shouldLogSuspicious()) {
                            logger.warn("Invalid IP format in header {}: {}", header, candidate);
                        }
                        continue;
                    }
                    leftmost = candidate;

                    if (!isTrustedProxy(candidate)) {
                        if (isPrivateIp(candidate) && shouldLogSuspicious()) {
                            logger.warn("Private IP in header {} (possible spoofing): {}", header, candidate);
                        }
                        return candidate;
                    }
                }

                if (leftmost != null) {
                    return leftmost;
                }
            }
        }

        return remoteAddr;
    }

    private boolean isSecurityEnabled() {
        return properties != null && 
               properties.getSecurity() != null && 
               properties.getSecurity().isEnabled();
    }

    private boolean isTrustedProxy(String ip) {
        if (properties == null || properties.getSecurity() == null || ip == null) {
            return false;
        }

        List<String> trustedProxies = properties.getSecurity().getTrustedProxies();

        if (trustedProxies == null || trustedProxies.isEmpty()) {
            return false;
        }

        for (String proxy : trustedProxies) {
            if (isIpInRange(ip, proxy)) {
                return true;
            }
        }

        return false;
    }

    private boolean isValidIpFormat(String ip) {
        if (ip == null || ip.isEmpty()) {
            return false;
        }

        try {
            if (ip.contains(".")) {
                String[] parts = ip.split("\\.");
                if (parts.length != 4) {
                    return false;
                }
                for (String part : parts) {
                    int num = Integer.parseInt(part);
                    if (num < 0 || num > 255) {
                        return false;
                    }
                }
            } else if (ip.contains(":")) {
                InetAddress.getByName(ip);
            }
            return true;
        } catch (NumberFormatException | UnknownHostException e) {
            return false;
        }
    }

    private boolean isPrivateIp(String ip) {
        if (ip == null) {
            return false;
        }

        try {
            InetAddress addr = InetAddress.getByName(ip);
            return addr.isSiteLocalAddress() || 
                   addr.isLoopbackAddress() || 
                   addr.isLinkLocalAddress();
        } catch (UnknownHostException e) {
            return false;
        }
    }

    boolean isIpInRange(String ip, String cidr) {
        try {
            byte[] ipBytes = toAddressBytes(ip);

            if (!cidr.contains("/")) {
                byte[] cidrBytes = toAddressBytes(cidr);
                return ipBytes.length == cidrBytes.length && Arrays.equals(ipBytes, cidrBytes);
            }

            String[] parts = cidr.split("/");
            byte[] cidrBytes = toAddressBytes(parts[0]);
            int prefixLength = Integer.parseInt(parts[1]);

            // Only compare addresses of the same family.
            if (ipBytes.length != cidrBytes.length) {
                return false;
            }
            if (prefixLength < 0 || prefixLength > ipBytes.length * 8) {
                return false;
            }

            int fullBytes = prefixLength / 8;
            int remainingBits = prefixLength % 8;

            for (int i = 0; i < fullBytes; i++) {
                if (ipBytes[i] != cidrBytes[i]) {
                    return false;
                }
            }

            if (remainingBits > 0) {
                int mask = 0xFF << (8 - remainingBits);
                if ((ipBytes[fullBytes] & mask) != (cidrBytes[fullBytes] & mask)) {
                    return false;
                }
            }

            return true;
        } catch (UnknownHostException | NumberFormatException e) {
            return false;
        }
    }

    /** The raw bytes of the address, with an IPv4-mapped IPv6 address reduced to IPv4. */
    private static byte[] toAddressBytes(String ip) throws UnknownHostException {
        byte[] bytes = InetAddress.getByName(ip).getAddress();
        if (bytes.length == 16 && isIpv4Mapped(bytes)) {
            byte[] ipv4 = new byte[4];
            System.arraycopy(bytes, 12, ipv4, 0, 4);
            return ipv4;
        }
        return bytes;
    }

    private static boolean isIpv4Mapped(byte[] bytes) {
        for (int i = 0; i < 10; i++) {
            if (bytes[i] != 0) {
                return false;
            }
        }
        return (bytes[10] & 0xFF) == 0xFF && (bytes[11] & 0xFF) == 0xFF;
    }

    private boolean shouldLogSuspicious() {
        return properties != null && 
               properties.getSecurity() != null && 
               properties.getSecurity().isLogSuspicious();
    }
}
