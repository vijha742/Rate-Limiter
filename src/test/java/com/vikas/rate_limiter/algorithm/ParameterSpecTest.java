package com.vikas.rate_limiter.algorithm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.vikas.rate_limiter.dto.RequestConfigDTO.Algorithm;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

class ParameterSpecTest {

    @Test
    void validParametersHaveNoError() {
        assertThat(ParameterSpec.validate(Algorithm.TOKEN_BUCKET, Map.of("capacity", 5, "refillRate", 1)))
                .isEmpty();
    }

    @Test
    void theMissingKeyIsNamed() {
        assertThat(ParameterSpec.validate(Algorithm.TOKEN_BUCKET, Map.of("capacity", 5)))
                .hasValueSatisfying(message -> assertThat(message).contains("refillRate"));
    }

    @Test
    void onlyTheCanonicalNamesAreAccepted() {
        assertThat(ParameterSpec.validate(Algorithm.LEAKY_BUCKET, Map.of("leakRate", 5)))
                .hasValueSatisfying(
                        message -> assertThat(message).contains("leakRate").contains("flowRate"));
    }

    @Test
    void requireThrowsWithTheMissingKeyName() {
        Map<String, Integer> parameters = new HashMap<>();
        parameters.put("leakRate", 5);

        assertThatThrownBy(() -> ParameterSpec.require(Algorithm.LEAKY_BUCKET, parameters))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("leakRate");
    }

    @Test
    void aNullAlgorithmIsRejected() {
        assertThatThrownBy(() -> ParameterSpec.require(null, Map.of("capacity", 1)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("null");
    }
}
