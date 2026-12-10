package com.staynest.api.payment;

import org.junit.jupiter.api.Test;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The signature paths of RazorpayPaymentGateway are pure HMAC checks and
 * are tested here with independently computed signatures. These tests
 * caught a real bug on introduction: the SDK's Utils.verify* methods
 * RETURN false on mismatch instead of throwing, and the gateway was
 * discarding that result and returning true — any forged signature
 * would have been accepted in live mode. (Same
 * construction Razorpay documents: hex HMAC-SHA256 of
 * "orderId|paymentId" with the key secret; hex HMAC of the raw body with
 * the webhook secret). createOrder/createRefund perform live network I/O
 * to api.razorpay.com and have no injectable client seam in the SDK
 * wrapper, so they are intentionally not exercised offline — they are
 * covered indirectly by PaymentServiceImpl's provider-exception handling
 * tests via the demo gateway.
 */
class RazorpayPaymentGatewayTest {

    private static final String KEY_SECRET = "rzp_key_secret_for_tests";
    private static final String WEBHOOK_SECRET = "whsec_for_tests";

    private RazorpayPaymentGateway gateway() {
        return new RazorpayPaymentGateway("rzp_test_key", KEY_SECRET, WEBHOOK_SECRET);
    }

    private static String hmacHex(String secret, String value) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return HexFormat.of().formatHex(mac.doFinal(value.getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void providerIsRazorpay() {
        assertThat(gateway().provider()).isEqualTo("RAZORPAY");
        assertThat(new DemoPaymentGateway("demo-secret").provider()).isEqualTo("RAZORPAY");
    }

    @Test
    void isConfiguredRequiresBothKeyAndSecret() {
        assertThat(gateway().isConfigured()).isTrue();
        assertThat(new RazorpayPaymentGateway("", KEY_SECRET, WEBHOOK_SECRET).isConfigured()).isFalse();
        assertThat(new RazorpayPaymentGateway("rzp_test_key", "  ", WEBHOOK_SECRET).isConfigured()).isFalse();
        assertThat(new RazorpayPaymentGateway(null, null, null).isConfigured()).isFalse();
    }

    @Test
    void validCheckoutSignatureVerifies() throws Exception {
        String signature = hmacHex(KEY_SECRET, "order_123|pay_456");

        assertThat(gateway().verifyCheckoutSignature("order_123", "pay_456", signature)).isTrue();
    }

    @Test
    void tamperedCheckoutSignatureRejected() throws Exception {
        String signature = hmacHex(KEY_SECRET, "order_123|pay_999");

        assertThat(gateway().verifyCheckoutSignature("order_123", "pay_456", signature)).isFalse();
        assertThat(gateway().verifyCheckoutSignature("order_123", "pay_456", "deadbeef")).isFalse();
    }

    @Test
    void checkoutSignatureSignedWithWrongSecretRejected() throws Exception {
        String signature = hmacHex("some-other-secret", "order_123|pay_456");

        assertThat(gateway().verifyCheckoutSignature("order_123", "pay_456", signature)).isFalse();
    }

    @Test
    void validWebhookSignatureVerifiesWithWebhookSecret() throws Exception {
        String body = "{\"event\":\"payment.captured\",\"id\":\"evt_1\"}";
        String signature = hmacHex(WEBHOOK_SECRET, body);

        assertThat(gateway().verifyWebhookSignature(body, signature)).isTrue();
    }

    @Test
    void webhookSignedWithKeySecretDoesNotVerify() throws Exception {
        // The exact confusion the dedicated webhook secret exists to
        // prevent: a body signed with the API key secret must fail.
        String body = "{\"event\":\"payment.captured\"}";
        String signature = hmacHex(KEY_SECRET, body);

        assertThat(gateway().verifyWebhookSignature(body, signature)).isFalse();
    }

    @Test
    void webhookFailsClosedWhenSecretNotConfigured() throws Exception {
        String body = "{}";
        String signature = hmacHex(WEBHOOK_SECRET, body);

        assertThat(new RazorpayPaymentGateway("k", KEY_SECRET, "").verifyWebhookSignature(body, signature)).isFalse();
        assertThat(new RazorpayPaymentGateway("k", KEY_SECRET, null).verifyWebhookSignature(body, signature)).isFalse();
    }

    @Test
    void tamperedWebhookBodyRejected() throws Exception {
        String signature = hmacHex(WEBHOOK_SECRET, "{\"amount\":100}");

        assertThat(gateway().verifyWebhookSignature("{\"amount\":999}", signature)).isFalse();
    }
}
