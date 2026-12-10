package com.staynest.api.payment;

import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.UUID;

/**
 * Offline gateway used when {@code app.payments.demo-mode} is true (the
 * default), so the whole booking → payment → refund lifecycle can be
 * exercised locally with no Razorpay account.
 *
 * <p>Signatures here are a REAL HMAC over the same inputs Razorpay signs —
 * they are not a constant like the previous {@code "demo_signature"} string.
 * That matters: a demo mode that accepts any input would let the demo path
 * diverge from the verified path, and a bug that only appears in production
 * would be untestable. Verifying the same construction in both modes means the
 * code under test is genuinely the code that runs in production.
 *
 * <p>Demo ids are namespaced ({@code order_demo_} / {@code pay_demo_} /
 * {@code rfnd_demo_}) so they can never collide with, or be mistaken for, a
 * real Razorpay identifier.
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "app.payments.demo-mode", havingValue = "true", matchIfMissing = true)
public class DemoPaymentGateway implements PaymentGateway {

    public static final String ORDER_PREFIX = "order_demo_";
    public static final String PAYMENT_PREFIX = "pay_demo_";
    static final String REFUND_PREFIX = "rfnd_demo_";

    /**
     * Local-only signing key. This is a shared demo secret with no access to
     * anything real; it exists so demo signatures are verifiable rather than
     * arbitrary. Overridable so an integration test can sign its own fixtures.
     */
    private final String secret;

    public DemoPaymentGateway(
            @org.springframework.beans.factory.annotation.Value(
                    "${app.payments.demo-signing-secret:demo-only-local-signing-secret}")
            String secret) {
        this.secret = secret;
    }

    @Override
    public String provider() {
        return "RAZORPAY";
    }

    @Override
    public String createOrder(long amountPaise, String currency, String receipt) {
        return ORDER_PREFIX + UUID.randomUUID().toString().replace("-", "");
    }

    @Override
    public String createRefund(String providerPaymentId, long amountPaise, String receipt) {
        return REFUND_PREFIX + UUID.randomUUID().toString().replace("-", "");
    }

    @Override
    public boolean verifyCheckoutSignature(String orderId, String paymentId, String signature) {
        if (orderId == null || paymentId == null || signature == null) {
            return false;
        }
        // The identifier the browser echoes back is forged by the client in
        // demo mode (there is no real checkout), so the signature is computed
        // over exactly those three values, mirroring Razorpay's construction.
        String expected = hmac(orderId + "|" + paymentId);
        return MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),
                signature.getBytes(StandardCharsets.UTF_8));
    }

    @Override
    public boolean verifyWebhookSignature(String rawBody, String signature) {
        if (rawBody == null || signature == null) {
            return false;
        }
        String expected = hmac(rawBody);
        return MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),
                signature.getBytes(StandardCharsets.UTF_8));
    }

    /** Exposed so tests (and the demo frontend) can produce valid signatures. */
    public String hmac(String value) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("Unable to compute demo signature", e);
        }
    }
}
