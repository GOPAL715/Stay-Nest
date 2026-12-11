package com.staynest.api.payment;

import org.junit.jupiter.api.Test;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;

import com.razorpay.Order;
import com.razorpay.OrderClient;
import com.razorpay.PaymentClient;
import com.razorpay.RazorpayClient;
import com.razorpay.RazorpayException;
import com.razorpay.Refund;
import org.json.JSONObject;
import org.mockito.MockedConstruction;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * The signature paths of RazorpayPaymentGateway are pure HMAC checks and
 * are tested here with independently computed signatures. These tests
 * caught a real bug on introduction: the SDK's Utils.verify* methods
 * RETURN false on mismatch instead of throwing, and the gateway was
 * discarding that result and returning true — any forged signature
 * would have been accepted in live mode. (Same
 * construction Razorpay documents: hex HMAC-SHA256 of
 * "orderId|paymentId" with the key secret; hex HMAC of the raw body with
 * the webhook secret). createOrder/createRefund are exercised offline
 * through the gateway's protected submitOrder/submitRefund seam (the SDK
 * client itself performs live network I/O and is the only untestable
 * residue); request building and exception translation are asserted here.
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
    void malformedSignatureFormatsAreRejectedNotThrown() {
        // Non-hex garbage signatures must come back false (whether the SDK
        // returns false or throws and the gateway converts), never propagate.
        assertThat(gateway().verifyCheckoutSignature("order_1", "pay_1", "zz-not-hex!!")).isFalse();
        assertThat(gateway().verifyWebhookSignature("{\"a\":1}", "zz-not-hex!!")).isFalse();
        assertThat(gateway().verifyCheckoutSignature("order_1", "pay_1", null)).isFalse();
        assertThat(gateway().verifyWebhookSignature("{\"a\":1}", null)).isFalse();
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

    // ── createOrder / createRefund via the protected network seam ──────────

    /** Fake gateway: captures the SDK request objects instead of doing HTTP. */
    private static final class FakeGateway extends RazorpayPaymentGateway {
        JSONObject capturedOrderOptions;
        String capturedRefundPaymentId;
        JSONObject capturedRefundRequest;
        String orderFailure;
        String refundFailure;

        FakeGateway() {
            super("rzp_test_key", KEY_SECRET, WEBHOOK_SECRET);
        }

        @Override
        protected String submitOrder(JSONObject options) throws RazorpayException {
            this.capturedOrderOptions = options;
            if (orderFailure != null) throw new RazorpayException(orderFailure);
            return "order_test_1";
        }

        @Override
        protected String submitRefund(String providerPaymentId, JSONObject request) throws RazorpayException {
            this.capturedRefundPaymentId = providerPaymentId;
            this.capturedRefundRequest = request;
            if (refundFailure != null) throw new RazorpayException(refundFailure);
            return "rfnd_test_1";
        }
    }

    @Test
    void createOrderBuildsSdkOptionsAndReturnsProviderId() throws Exception {
        FakeGateway gateway = new FakeGateway();

        String orderId = gateway.createOrder(250000L, "INR", "booking-9");

        assertThat(orderId).isEqualTo("order_test_1");
        assertThat(gateway.capturedOrderOptions.getLong("amount")).isEqualTo(250000L);
        assertThat(gateway.capturedOrderOptions.getString("currency")).isEqualTo("INR");
        assertThat(gateway.capturedOrderOptions.getString("receipt")).isEqualTo("booking-9");
    }

    @Test
    void createOrderProviderFailureIsTranslatedWithoutLeakingDetail() {
        FakeGateway gateway = new FakeGateway();
        gateway.orderFailure = "account rzp_live_SECRETXYZ rejected: bad signature";

        PaymentProviderException ex = assertThrows(PaymentProviderException.class,
                () -> gateway.createOrder(100L, "INR", "r1"));

        assertThat(ex.getMessage()).isEqualTo("Order creation failed at the payment provider");
        assertThat(ex.getMessage()).doesNotContain("SECRETXYZ");
        assertThat(ex.getCause()).isInstanceOf(RazorpayException.class);
    }

    @Test
    void createRefundBuildsSdkRequestAndReturnsProviderId() throws Exception {
        FakeGateway gateway = new FakeGateway();

        String refundId = gateway.createRefund("pay_123", 45000L, "booking-9-refund");

        assertThat(refundId).isEqualTo("rfnd_test_1");
        assertThat(gateway.capturedRefundPaymentId).isEqualTo("pay_123");
        assertThat(gateway.capturedRefundRequest.getLong("amount")).isEqualTo(45000L);
    }

    @Test
    void createRefundProviderFailureIsTranslatedWithoutLeakingDetail() {
        FakeGateway gateway = new FakeGateway();
        gateway.refundFailure = "internal detail SECRETABC";

        PaymentProviderException ex = assertThrows(PaymentProviderException.class,
                () -> gateway.createRefund("pay_123", 100L, "r"));

        assertThat(ex.getMessage()).isEqualTo("Refund failed at the payment provider");
        assertThat(ex.getMessage()).doesNotContain("SECRETABC");
        assertThat(ex.getCause()).isInstanceOf(RazorpayException.class);
    }

    /**
     * The submit seams themselves, against a mock-constructed SDK client:
     * verifies the gateway actually calls orders.create / payments.refund
     * with the built request and returns the provider "id" field. Only the
     * inner HTTP transport of the real SDK remains unexercised offline.
     */
    @Test
    void submitSeamsCallSdkClientsAndReturnIds() throws Exception {
        Order orderResponse = Mockito.mock(Order.class);
        Mockito.when(orderResponse.get("id")).thenReturn("order_sdk_1");
        Refund refundResponse = Mockito.mock(Refund.class);
        Mockito.when(refundResponse.get("id")).thenReturn("rfnd_sdk_1");

        OrderClient orders = Mockito.mock(OrderClient.class);
        Mockito.when(orders.create(Mockito.any(JSONObject.class))).thenReturn(orderResponse);
        PaymentClient payments = Mockito.mock(PaymentClient.class);
        Mockito.when(payments.refund(Mockito.anyString(), Mockito.any(JSONObject.class)))
                .thenReturn(refundResponse);

        try (MockedConstruction<RazorpayClient> constructions = Mockito.mockConstruction(
                RazorpayClient.class, (mock, context) -> {
                    ReflectionTestUtils.setField(mock, "orders", orders);
                    ReflectionTestUtils.setField(mock, "payments", payments);
                })) {
            RazorpayPaymentGateway gateway = gateway();

            assertThat(gateway.createOrder(12345L, "INR", "booking-1")).isEqualTo("order_sdk_1");
            assertThat(gateway.createRefund("pay_1", 500L, "booking-1")).isEqualTo("rfnd_sdk_1");
            assertThat(constructions.constructed()).hasSize(2);
        }
        Mockito.verify(orders).create(Mockito.any(JSONObject.class));
        Mockito.verify(payments).refund(Mockito.eq("pay_1"), Mockito.any(JSONObject.class));
    }
}
