package com.staynest.api.service;

import com.staynest.api.dto.request.CreateAmenityRequest;
import com.staynest.api.dto.response.AmenityResponse;
import com.staynest.api.entity.Amenity;
import com.staynest.api.exception.BusinessRuleException;
import com.staynest.api.mapper.PropertyMapper;
import com.staynest.api.repository.AmenityRepository;
import com.staynest.api.service.impl.AmenityServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * AmenityServiceImpl had no tests (JaCoCo: 13/14 lines missed). The
 * @Cacheable/@CacheEvict annotations are inert when the impl is used
 * directly; cache behaviour itself is covered by the Docker e2e run and
 * the RedisConfig tests.
 */
@ExtendWith(MockitoExtension.class)
class AmenityServiceImplTest {

    @Mock private AmenityRepository amenityRepository;
    @Mock private PropertyMapper propertyMapper;

    @InjectMocks
    private AmenityServiceImpl service;

    @BeforeEach
    void setUp() {
        // Lenient: the duplicate-name path throws before mapping.
        org.mockito.Mockito.lenient().when(propertyMapper.toAmenityResponse(any(Amenity.class))).thenAnswer(inv -> {
            Amenity a = inv.getArgument(0);
            return AmenityResponse.builder().name(a.getName()).icon(a.getIcon()).category(a.getCategory()).build();
        });
    }

    @Test
    void getAllAmenitiesMapsEverything() {
        Amenity wifi = Amenity.builder().name("WiFi").icon("wifi").category("Connectivity").build();
        Amenity pool = Amenity.builder().name("Pool").icon("pool").category("Luxury").build();
        when(amenityRepository.findAll()).thenReturn(List.of(wifi, pool));

        var result = service.getAllAmenities();

        assertThat(result).extracting(AmenityResponse::getName).containsExactly("WiFi", "Pool");
    }

    @Test
    void addAmenityTrimsAndSaves() {
        when(amenityRepository.existsByName("Sauna")).thenReturn(false);
        UUID adminId = UUID.randomUUID();

        AmenityResponse response = service.addAmenity(
                CreateAmenityRequest.builder().name("  Sauna  ").icon("sauna-icon").category("Wellness").build(),
                adminId);

        assertThat(response.getName()).isEqualTo("Sauna");
        ArgumentCaptor<Amenity> captor = ArgumentCaptor.forClass(Amenity.class);
        verify(amenityRepository).save(captor.capture());
        assertThat(captor.getValue().getIcon()).isEqualTo("sauna-icon");
        assertThat(captor.getValue().getCategory()).isEqualTo("Wellness");
    }

    @Test
    void addAmenityDuplicateNameRejectedAfterTrim() {
        when(amenityRepository.existsByName("WiFi")).thenReturn(true);

        BusinessRuleException ex = assertThrows(BusinessRuleException.class, () -> service.addAmenity(
                CreateAmenityRequest.builder().name("  WiFi ").build(), UUID.randomUUID()));

        assertThat(ex.getMessage()).contains("already exists");
        verify(amenityRepository, never()).save(any());
    }
}
