package com.vikas.rate_limiter.algorithm;

import com.vikas.rate_limiter.dto.RequestConfigDTO.Algorithm;

import lombok.Data;

import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

// NOTE: No synchronized: the Lua script is the atomicity guarantee.
@Data
@Component
public class SlidingWindowRateLimitAlgorithm implements RateLimitAlgorithm {

    // Makes the sorted-set member unique, so two requests in the same millisecond
    // are two entries and not one (the old key was the timestamp itself).
    private static final AtomicLong SEQUENCE = new AtomicLong();

    private final StringRedisTemplate template;
    private final RedisScript<List> script = getScript();

    public SlidingWindowRateLimitAlgorithm(StringRedisTemplate template) {
        this.template = template;
    }

    @Override
    public List<Long> acceptRequest(String key, Map<String, Integer> parameters) {
        ParameterSpec.require(Algorithm.SLIDING_WINDOW, parameters);
        int maxRequests = parameters.get("maxRequests");
        int windowTime = parameters.get("windowTime");
        long now = System.currentTimeMillis();
        return template.execute(
                this.script,
                List.of(key),
                Integer.toString(windowTime),
                Integer.toString(maxRequests),
                Long.toString(now),
                Integer.toString(windowTime * 2),
                now + "-" + SEQUENCE.incrementAndGet());
    }

    @Override
    public RedisScript<List> getScript() {
        DefaultRedisScript<List> script = new DefaultRedisScript<>();
        script.setLocation(new ClassPathResource("scripts/sliding-window.lua"));
        script.setResultType(List.class);
        return script;
    }
}
