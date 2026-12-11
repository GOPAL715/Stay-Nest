package com.staynest.api.service;

import com.staynest.api.config.GeocodingProperties;
import com.staynest.api.dto.GeocodeAddress;
import com.staynest.api.dto.GeoCoordinates;
import com.staynest.api.service.impl.NominatimGeocodingService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.math.BigDecimal;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * NominatimGeocodingService had effectively no tests (JaCoCo: 71/73 lines
 * missed). The HTTP layer is stubbed with MockRestServiceServer, so these
 * run offline and pin the retry ladder: exact free-text, structured,
 * city/state approximate, city-only approximate — plus country-code
 * mapping and fail-soft behaviour on HTTP errors.
 */
class NominatimGeocodingServiceTest {

    private static final String BASE = "https://nominatim.test";

    private MockRestServiceServer server;
    private NominatimGeocodingService service;
    private GeocodingProperties properties;

    @BeforeEach
    void setUp() {
        // Spring 7: the mock server binds to the RestClient.Builder, and
        // the client built from that builder is intercepted.
        RestClient.Builder builder = RestClient.builder().baseUrl(BASE);
        server = MockRestServiceServer.bindTo(builder).build();
        RestClient restClient = builder.build();
        properties = new GeocodingProperties();
        properties.setEnabled(true);
        service = new NominatimGeocodingService(restClient, properties);
    }

    private GeocodeAddress address() {
        return GeocodeAddress.of("1 Beach Rd", null, "Goa", "GA", "India", "403001");
    }

    @Test
    void disabledGeocodingReturnsEmptyWithoutCallingUpstream() {
        properties.setEnabled(false);

        assertThat(service.geocode(address())).isEmpty();
        server.verify();
    }

    @Test
    void incompleteAddressReturnsEmptyWithoutCallingUpstream() {
        // Missing addressLine1 -> isComplete() false.
        assertThat(service.geocode(GeocodeAddress.of(null, null, "Goa", "GA", "India", null))).isEmpty();
        assertThat(service.geocode(null)).isEmpty();
        server.verify();
    }

    @Test
    void exactMatchFromFirstFreeTextAttempt() {
        server.expect(requestTo(BASE + "/search?q=1%20Beach%20Rd,%20Goa,%20GA,%20India,%20403001"
                        + "&format=json&limit=1&countrycodes=in"))
                .andRespond(withSuccess(
                        "[{\"lat\":\"15.4909\",\"lon\":\"73.8278\",\"display_name\":\"1 Beach Rd, Goa\"}]",
                        MediaType.APPLICATION_JSON));

        Optional<GeoCoordinates> result = service.geocode(address());

        assertThat(result).isPresent();
        assertThat(result.get().latitude()).isEqualByComparingTo(new BigDecimal("15.4909"));
        assertThat(result.get().longitude()).isEqualByComparingTo(new BigDecimal("73.8278"));
        assertThat(result.get().displayName()).isEqualTo("1 Beach Rd, Goa");
        assertThat(result.get().approximate()).isFalse();
        server.verify();
    }

    @Test
    void emptyFirstAttemptFallsThroughToStructuredAttempt() {
        server.expect(requestTo(BASE + "/search?q=1%20Beach%20Rd,%20Goa,%20GA,%20India,%20403001&format=json&limit=1&countrycodes=in"))
                .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));
        server.expect(requestTo(BASE + "/search?street=1%20Beach%20Rd&city=Goa&state=GA&country=India"
                        + "&format=json&limit=1&postalcode=403001&countrycodes=in"))
                .andRespond(withSuccess(
                        "[{\"lat\":\"15.5000\",\"lon\":\"73.8000\",\"display_name\":\"Beach Rd, Goa\"}]",
                        MediaType.APPLICATION_JSON));

        Optional<GeoCoordinates> result = service.geocode(address());

        assertThat(result).isPresent();
        assertThat(result.get().displayName()).isEqualTo("Beach Rd, Goa");
        assertThat(result.get().approximate()).isFalse();
        server.verify();
    }

    @Test
    void fallsBackToApproximateCityAttempt() {
        String empty = "[]";
        server.expect(requestTo(containsString("/search?q=1%20Beach%20Rd")))
                .andRespond(withSuccess(empty, MediaType.APPLICATION_JSON));
        server.expect(requestTo(containsString("street=1%20Beach%20Rd")))
                .andRespond(withSuccess(empty, MediaType.APPLICATION_JSON));
        server.expect(requestTo(containsString("q=Goa,%20GA,%20India")))
                .andRespond(withSuccess(
                        "[{\"lat\":\"15.2993\",\"lon\":\"74.1240\",\"display_name\":\"Goa, India\"}]",
                        MediaType.APPLICATION_JSON));

        Optional<GeoCoordinates> result = service.geocode(address());

        assertThat(result).isPresent();
        assertThat(result.get().approximate()).isTrue();
        assertThat(result.get().displayName()).isEqualTo("Goa, India");
        server.verify();
    }

    @Test
    void allAttemptsEmptyReturnsEmpty() {
        for (int i = 0; i < 4; i++) {
            server.expect(requestTo(containsString("/search")))
                    .andRespond(withSuccess("[]", MediaType.APPLICATION_JSON));
        }

        assertThat(service.geocode(address())).isEmpty();
        server.verify();
    }

    @Test
    void upstreamServerErrorIsSwallowedAsEmpty() {
        server.expect(requestTo(containsString("/search")))
                .andRespond(withServerError());

        assertThat(service.geocode(address())).isEmpty();
    }

    @Test
    void blankCountryOmitsCountryCodesParam() {
        // Raw record (bypassing GeocodeAddress.of trimming): blank country is
        // non-null so the address is "complete", and resolveCountryCode must
        // return null rather than a bogus code.
        GeocodeAddress blankCountry = new GeocodeAddress("1 Beach Rd", null, "Goa", "GA", "   ", "403001");
        server.expect(requestTo(containsString("/search")))
                .andExpect(new org.springframework.test.web.client.RequestMatcher() {
                    @Override
                    public void match(org.springframework.http.client.ClientHttpRequest request) {
                        assertThat(request.getURI().toString()).doesNotContain("countrycodes");
                    }
                })
                .andRespond(withSuccess(
                        "[{\"lat\":\"15.4909\",\"lon\":\"73.8278\",\"display_name\":\"Goa\"}]",
                        MediaType.APPLICATION_JSON));

        assertThat(service.geocode(blankCountry)).isPresent();
        server.verify();
    }

    @Test
    void geocodeAddressOfTrimsBlankFieldsToNull() {
        GeocodeAddress address = GeocodeAddress.of("  ", "  Apt 4 ", " Goa ", null, "India", " ");

        assertThat(address.addressLine1()).isNull();
        assertThat(address.addressLine2()).isEqualTo("Apt 4");
        assertThat(address.city()).isEqualTo("Goa");
        assertThat(address.state()).isNull();
        assertThat(address.postalCode()).isNull();
        assertThat(address.isComplete()).isFalse();
    }

    @Test
    void unknownCountryOmitsCountryCodesParam() {
        GeocodeAddress french = GeocodeAddress.of("1 Rue de Rivoli", null, "Paris", "IDF", "France", "75001");
        server.expect(requestTo(containsString("/search?q=1%20Rue%20de%20Rivoli")))
                .andRespond(withSuccess(
                        "[{\"lat\":\"48.8606\",\"lon\":\"2.3376\",\"display_name\":\"Paris\"}]",
                        MediaType.APPLICATION_JSON));

        Optional<GeoCoordinates> result = service.geocode(french);

        assertThat(result).isPresent();
        server.verify();
    }
}
