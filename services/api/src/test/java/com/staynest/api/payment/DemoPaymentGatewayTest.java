package com.staynest.api.payment;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * DemoPaymentGateway direct tests: namespaced ids, real HMAC signatures
 * (the demo path exercises the same verification construction as live
 * Razorpay), and null-input rejection on both verify paths.
 */
class DemoPaymentGatewayTest {

    private final DemoPaymentGateway gateway = new DemoPaymentGateway("demo-secret-for-tests");

    @Test
    void providerIsRazorpay() {
        assertThat(gateway.provider()).isEqualTo("RAZORPAY");
    }

    @Test
    void createOrderAndRefundUseNamespacedUniqueIds() {
        String first = gateway.createOrder(1000L, "INR", "booking-1");
        String second = gateway.createOrder(1000L, "INR", "booking-1");
        String refund = gateway.createRefund("pay_1", 500L, "booking-1");

        assertThat(first).startsWith(DemoPaymentGateway.ORDER_PREFIX);
        assertThat(second).startsWith(DemoPaymentGateway.ORDER_PREFIX);
        assertThat(first).isNotEqualTo(second);
        assertThat(refund).startsWith("rfnd_demo_");
    }

    @Test
    void checkoutSignatureRoundTripsAndTamperFails() {
        String signature = gateway.hmac("order_1|pay_1");

        assertThat(gateway.verifyCheckoutSignature("order_1", "pay_1", signature)).isTrue();
        assertThat(gateway.verifyCheckoutSignature("order_1", "pay_2", signature)).isFalse();
        assertThat(gateway.verifyCheckoutSignature("order_1", "pay_1", "deadbeef")).isFalse();
    }

    @Test
    void checkoutSignatureRejectsNullInputs() {
        String signature = gateway.hmac("order_1|pay_1");

        assertThat(gateway.verifyCheckoutSignature(null, "pay_1", signature)).isFalse();
        assertThat(gateway.verifyCheckoutSignature("order_1", null, signature)).isFalse();
        assertThat(gateway.verifyCheckoutSignature("order_1", "pay_1", null)).isFalse();
    }

    @Test
    void webhookSignatureRoundTripsAndRejectsNulls() {
        String body = "{\"event\":\"payment.captured\"}";
        String signature = gateway.hmac(body);

        assertThat(gateway.verifyWebhookSignature(body, signature)).isTrue();
        assertThat(gateway.verifyWebhookSignature(body + " ", signature)).isFalse();
        assertThat(gateway.verifyWebhookSignature(null, signature)).isFalse();
        assertThat(gateway.verifyWebhookSignature(body, null)).isFalse();
    }
}
