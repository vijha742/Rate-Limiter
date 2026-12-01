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

// NOTE: No synchronized: the Lua script is the atomicity guarantee.
@Data
@Component
public class LeakyBucketRateLimitAlgorithm implements RateLimitAlgorithm {

    private final StringRedisTemplate template;
    private final RedisScript<List> script = getScript();

    public LeakyBucketRateLimitAlgorithm(StringRedisTemplate template) {
        this.template = template;
    }

    @Override
    public List<Long> acceptRequest(String key, Map<String, Integer> parameters) {
        ParameterSpec.require(Algorithm.LEAKY_BUCKET, parameters);
        int capacity = parameters.get("capacity");
        int flowRate = parameters.get("flowRate");
        return template.execute(
                this.script,
                List.of(key),
                Integer.toString(capacity),
                Long.toString(System.currentTimeMillis()),
                Integer.toString(flowRate),
                "600000");
    }

    @Override
    public RedisScript<List> getScript() {
        DefaultRedisScript<List> script = new DefaultRedisScript<>();
        script.setLocation(new ClassPathResource("scripts/leaky-bucket.lua"));
        script.setResultType(List.class);
        return script;
    }
}
