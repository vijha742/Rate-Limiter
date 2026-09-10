package com.vikas.rate_limiter.algorithm;

import com.vikas.rate_limiter.dto.RequestConfigDTO.Algorithm;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Canonical parameter names and the required keys per algorithm.
 *
 * <p>Accepted names: capacity, refillRate, maxRequests, windowSize, windowTime, flowRate.
 */
public final class ParameterSpec {

    private static final Map<Algorithm, List<String>> REQUIRED =
            Map.of(
                    Algorithm.TOKEN_BUCKET, List.of("capacity", "refillRate"),
                    Algorithm.LEAKY_BUCKET, List.of("capacity", "flowRate"),
                    Algorithm.FIXED_WINDOW, List.of("maxRequests", "windowSize"),
                    Algorithm.SLIDING_WINDOW, List.of("maxRequests", "windowTime"));

    private static final List<String> CANONICAL =
            List.of("capacity", "refillRate", "maxRequests", "windowSize", "windowTime", "flowRate");

    private ParameterSpec() {}

    public static List<String> canonicalNames() {
        return CANONICAL;
    }

    public static List<String> requiredFor(Algorithm algorithm) {
        return REQUIRED.getOrDefault(algorithm, List.of());
    }

    /** @return an error message describing what is wrong, or empty when the parameters are valid */
    public static Optional<String> validate(Algorithm algorithm, Map<String, Integer> parameters) {
        if (algorithm == null) {
            return Optional.of("Algorithm cannot be null. Accepted algorithms: " + List.of(Algorithm.values()));
        }
        if (parameters == null || parameters.isEmpty()) {
            return Optional.of(
                    "Parameters cannot be null or empty for "
                            + algorithm
                            + ". Required parameters: "
                            + requiredFor(algorithm)
                            + ". Accepted parameter names: "
                            + CANONICAL);
        }
        List<String> missing =
                requiredFor(algorithm).stream()
                        .filter(key -> !parameters.containsKey(key) || parameters.get(key) == null)
                        .toList();
        List<String> unknown = parameters.keySet().stream().filter(key -> !CANONICAL.contains(key)).toList();
        if (!missing.isEmpty() || !unknown.isEmpty()) {
            StringBuilder message = new StringBuilder();
            if (!unknown.isEmpty()) {
                message.append("Unknown parameter(s) ").append(unknown).append(". ");
            }
            if (!missing.isEmpty()) {
                message.append("Missing required parameter(s) ")
                        .append(missing)
                        .append(" for ")
                        .append(algorithm)
                        .append(". ");
            }
            message.append("Accepted parameter names: ").append(CANONICAL);
            return Optional.of(message.toString());
        }
        return Optional.empty();
    }

    /** Same as {@link #validate} but throws instead of returning the message. */
    public static void require(Algorithm algorithm, Map<String, Integer> parameters) {
        validate(algorithm, parameters)
                .ifPresent(
                        message -> {
                            throw new IllegalArgumentException(message);
                        });
    }
}
