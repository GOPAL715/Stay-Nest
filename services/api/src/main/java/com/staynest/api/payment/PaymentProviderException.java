package com.staynest.api.payment;

/**
 * Raised when the payment provider is unreachable or rejects a call.
 *
 * <p>Carries a message that is safe to return to the client. The underlying
 * cause is kept for logs, but provider messages can name the account, the key
 * or internal Razorpay objects, so they are never surfaced verbatim.
 */
public class PaymentProviderException extends RuntimeException {

    public PaymentProviderException(String message, Throwable cause) {
        super(message, cause);
    }

    public PaymentProviderException(String message) {
        super(message);
    }
}
