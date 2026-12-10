package com.staynest.api.webhook;

/**
 * What happened to one provider callback.
 *
 * <p>Returned rather than thrown so the controller can log a precise outcome
 * and decide the HTTP status without the service having to know about HTTP.
 */
public record WebhookProcessingResult(
        Outcome outcome,
        String eventId,
        String eventType,
        String detail) {

    public enum Outcome {
        /** Applied to local state. */
        PROCESSED,
        /** A repeat of an event already applied — safe no-op. */
        DUPLICATE,
        /** Verified, but the event type carries no local meaning. */
        IGNORED,
        /** Signature did not verify. Must not be trusted. */
        REJECTED,
        /** Verified and understood, but the local write failed. Retryable. */
        FAILED
    }

    public static WebhookProcessingResult processed(String eventId, String eventType, String detail) {
        return new WebhookProcessingResult(Outcome.PROCESSED, eventId, eventType, detail);
    }

    public static WebhookProcessingResult duplicate(String eventId, String eventType) {
        return new WebhookProcessingResult(Outcome.DUPLICATE, eventId, eventType, "already processed");
    }

    public static WebhookProcessingResult ignored(String eventId, String eventType, String detail) {
        return new WebhookProcessingResult(Outcome.IGNORED, eventId, eventType, detail);
    }

    public static WebhookProcessingResult rejected(String detail) {
        return new WebhookProcessingResult(Outcome.REJECTED, null, null, detail);
    }

    public static WebhookProcessingResult failed(String eventId, String eventType, String detail) {
        return new WebhookProcessingResult(Outcome.FAILED, eventId, eventType, detail);
    }
}
