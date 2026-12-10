package com.staynest.api.mapper;

import com.staynest.api.dto.response.PlatformConfigResponse;
import com.staynest.api.entity.PlatformConfig;
import com.staynest.api.entity.User;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Direct test of the MapStruct-generated PlatformConfigMapperImpl
 * (previously 16/17 lines missed — service tests mock the mapper).
 * Note the response deliberately exposes updatedAt but not the admin
 * who changed the value.
 */
class PlatformConfigMapperTest {

    private final PlatformConfigMapper mapper = new PlatformConfigMapperImpl();

    private PlatformConfig config(String key, String value) {
        Instant now = Instant.parse("2026-06-01T10:00:00Z");
        PlatformConfig config = PlatformConfig.builder()
                .configKey(key)
                .configValue(value)
                .description("Platform fee percent")
                .updatedByAdmin(User.builder().email("admin@example.com").build())
                .createdAt(now)
                .updatedAt(now)
                .build();
        config.setId(UUID.randomUUID());
        return config;
    }

    @Test
    void toResponseMapsAllExposedFields() {
        PlatformConfig config = config("service_fee_percent", "12");

        PlatformConfigResponse response = mapper.toResponse(config);

        assertThat(response.getId()).isEqualTo(config.getId());
        assertThat(response.getConfigKey()).isEqualTo("service_fee_percent");
        assertThat(response.getConfigValue()).isEqualTo("12");
        assertThat(response.getDescription()).isEqualTo("Platform fee percent");
        assertThat(response.getUpdatedAt()).isEqualTo(config.getUpdatedAt());
    }

    @Test
    void toResponseListMapsEachElement() {
        List<PlatformConfigResponse> responses = mapper.toResponseList(List.of(
                config("service_fee_percent", "12"),
                config("tax_percent", "18")));

        assertThat(responses).hasSize(2);
        assertThat(responses).extracting(PlatformConfigResponse::getConfigKey)
                .containsExactly("service_fee_percent", "tax_percent");
    }

    @Test
    void nullInputsMapToNullAndEmpty() {
        assertThat(mapper.toResponse(null)).isNull();
        assertThat(mapper.toResponseList(null)).isNull();
        assertThat(mapper.toResponseList(List.of())).isEmpty();
    }
}
