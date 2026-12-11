package com.staynest.api.payment;

import com.razorpay.RazorpayClient;
import com.razorpay.RazorpayException;
import com.razorpay.Utils;
import lombok.extern.slf4j.Slf4j;
import org.json.JSONObject;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * Live Razorpay implementation of {@link PaymentGateway}.
 *
 * <p>Razorpay keeps the API key secret and the webhook secret separate: the
 * webhook secret signs server-to-server deliveries and is configured
 * independently in the Razorpay dashboard. Verifying a webhook with the API
 * key secret therefore never matches a genuine delivery, and — worse — would
 * tie two independently rotatable credentials together. This class reads them
 * from separate properties for that reason.
 *
 * <p>Only the webhook path here is a pure signature check; the order and refund
 * calls perform network I/O and are always invoked OUTSIDE a database
 * transaction by {@link com.staynest.api.service.impl.PaymentServiceImpl}.
 */
@Component
@ConditionalOnProperty(name = "app.payments.demo-mode", havingValue = "false")
@Slf4j
public class RazorpayPaymentGateway implements PaymentGateway {

    private final String keyId;
    private final String keySecret;
    private final String webhookSecret;

    public RazorpayPaymentGateway(
            @Value("${razorpay.key.id:}") String keyId,
            @Value("${razorpay.key.secret:}") String keySecret,
            @Value("${razorpay.webhook-secret:}") String webhookSecret) {
        this.keyId = keyId;
        this.keySecret = keySecret;
        this.webhookSecret = webhookSecret;
    }

    @Override
    public String provider() {
        return "RAZORPAY";
    }

    /** True when live Razorpay credentials are present. Demo mode needs none. */
    public boolean isConfigured() {
        return keyId != null && !keyId.isBlank() && keySecret != null && !keySecret.isBlank();
    }

    @Override
    public String createOrder(long amountPaise, String currency, String receipt) {
        JSONObject options = new JSONObject();
        options.put("amount", amountPaise);
        options.put("currency", currency);
        options.put("receipt", receipt);
        try {
            return submitOrder(options);
        } catch (RazorpayException e) {
            // The provider message is not echoed to the client: it can contain
            // account-identifying detail. A stable application code is returned.
            throw new PaymentProviderException("Order creation failed at the payment provider", e);
        }
    }

    @Override
    public String createRefund(String providerPaymentId, long amountPaise, String receipt) {
        JSONObject request = new JSONObject();
        request.put("amount", amountPaise);
        try {
            return submitRefund(providerPaymentId, request);
        } catch (RazorpayException e) {
            throw new PaymentProviderException("Refund failed at the payment provider", e);
        }
    }

    /**
     * Network seam: performs the actual Razorpay order call. Protected (not
     * private) so tests can substitute a fake and verify request building and
     * exception translation offline — the SDK client itself has no injectable
     * HTTP transport. Production behaviour is exactly this method.
     */
    protected String submitOrder(JSONObject options) throws RazorpayException {
        return new RazorpayClient(keyId, keySecret).orders.create(options).get("id");
    }

    /** Network seam for refunds; see {@link #submitOrder(JSONObject)}. */
    protected String submitRefund(String providerPaymentId, JSONObject request) throws RazorpayException {
        return new RazorpayClient(keyId, keySecret)
                .payments.refund(providerPaymentId, request).get("id");
    }

    @Override
    public boolean verifyCheckoutSignature(String orderId, String paymentId, String signature) {
        JSONObject attributes = new JSONObject();
        attributes.put("razorpay_order_id", orderId);
        attributes.put("razorpay_payment_id", paymentId);
        attributes.put("razorpay_signature", signature);
        try {
            // The SDK RETURNS false on mismatch (it does not only throw) —
            // the boolean must be propagated, not discarded.
            return Utils.verifyPaymentSignature(attributes, keySecret);
        } catch (Exception e) {
            // RazorpayException for provider-side failures, but malformed
            // attributes (e.g. a missing signature key) surface as
            // org.json.JSONException — also a plain "not verified".
            log.warn("Checkout signature verification failed [orderId={}]", orderId);
            return false;
        }
    }

    @Override
    public boolean verifyWebhookSignature(String rawBody, String signature) {
        if (webhookSecret == null || webhookSecret.isBlank()) {
            // Fail closed. Verifying with the API key secret instead would be
            // wrong: Razorpay signs webhooks with the dedicated webhook secret.
            log.error("RAZORPAY_WEBHOOK_SECRET is not configured — rejecting webhook delivery");
            return false;
        }
        try {
            // As above: propagate the SDK's boolean verdict.
            return Utils.verifyWebhookSignature(rawBody, signature, webhookSecret);
        } catch (Exception e) {
            // See verifyCheckoutSignature: malformed input must read as
            // "not verified", never escape as an exception.
            log.warn("Webhook signature verification failed");
            return false;
        }
    }
}
