package com.staynest.api.payment;

/**
 * The seam between the payment lifecycle and the Razorpay SDK.
 *
 * <h2>Why this exists</h2>
 * Order creation and refunds are the only two places the application performs
 * network I/O with an external provider. Keeping them behind this interface
 * means the interesting part — transaction boundaries, idempotency, state
 * transitions, ownership — can be exercised against a REAL PostgreSQL database
 * with a deterministic gateway, instead of being mocked into uselessness. It
 * also makes the demo mode a first-class implementation rather than a boolean
 * threaded through the service.
 *
 * <p>Implementations must be side-effect free with respect to local database
 * state: they call Razorpay and return, they never persist.
 */
public interface PaymentGateway {

    /** Provider identifier recorded on payments and provider events. */
    String provider();

    /**
     * Creates a provider order.
     *
     * @param amountPaise amount in the currency's minor unit, from trusted
     *                    server-side data only
     * @param receipt     provider-visible reference (the booking id)
     * @return the provider order id
     */
    String createOrder(long amountPaise, String currency, String receipt);

    /**
     * Issues a refund against a captured provider payment.
     *
     * @return the provider refund id
     */
    String createRefund(String providerPaymentId, long amountPaise, String receipt);

    /**
     * Verifies the signature Razorpay returns to the browser checkout.
     *
     * @return true when the signature is valid for this order/payment pair
     */
    boolean verifyCheckoutSignature(String orderId, String paymentId, String signature);

    /**
     * Verifies a webhook signature against the RAW request body.
     *
     * <p>The raw body must be used verbatim: any parse-and-reserialise step
     * changes the bytes and the HMAC no longer matches.
     */
    boolean verifyWebhookSignature(String rawBody, String signature);
}
