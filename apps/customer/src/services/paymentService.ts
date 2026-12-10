import { apiFetch } from './apiFetch';
import type { ApiEnvelope, Payment } from '../types/api';
import { formatApiErrorMessage } from '../utils/apiError';

/**
 * Payment API client.
 *
 * ## Amount is never sent
 * `createPaymentOrder` takes only a booking id. The server derives the amount
 * from the booking, so a tampered request cannot change what is charged.
 *
 * ## Idempotency
 * Every mutating call carries an `Idempotency-Key`. A double-click, a retried
 * request or a flaky network therefore returns the ORIGINAL result instead of
 * creating a second order. The key is generated per logical attempt and reused
 * on retry â€” a fresh key on retry would defeat the purpose.
 *
 * ## Demo mode
 * The server supplies the identifiers a real Razorpay checkout would return
 * (`demoCheckout`). They are echoed back to /verify exactly as the real SDK
 * would, so the server performs its genuine signature check either way. The
 * Razorpay SECRET key is never present here and never reaches the browser.
 */

/** A key that identifies one logical payment attempt. */
export function createIdempotencyKey(scope: string): string {
  const random =
    typeof crypto !== 'undefined' && 'randomUUID' in crypto
      ? crypto.randomUUID()
      : `${Date.now()}-${Math.random().toString(36).slice(2)}`;
  return `${scope}-${random}`;
}

async function parsePaymentResponse(res: Response): Promise<Payment> {
  const json = (await res.json()) as ApiEnvelope<Payment>;
  if (!res.ok || !json.success) {
    throw new Error(formatApiErrorMessage(json));
  }
  return json.data;
}

export async function fetchPaymentForBooking(bookingId: string): Promise<Payment | null> {
  const res = await apiFetch(`/api/v1/payments/bookings/${bookingId}`);
  const json = (await res.json()) as ApiEnvelope<Payment | null>;
  if (res.status === 404) return null;
  if (!res.ok || !json.success) {
    throw new Error(formatApiErrorMessage(json));
  }
  return json.data ?? null;
}

export async function createPaymentOrder(
  bookingId: string,
  idempotencyKey: string = createIdempotencyKey('order'),
): Promise<Payment> {
  const res = await apiFetch('/api/v1/payments/orders', {
    method: 'POST',
    headers: {
      'Content-Type': 'application/json',
      'Idempotency-Key': idempotencyKey,
    },
    body: JSON.stringify({ bookingId }),
  });
  return parsePaymentResponse(res);
}

/**
 * Completes the checkout.
 *
 * In demo mode this submits the identifiers the server issued. In live mode
 * the Razorpay SDK's `handler` calls this with the real order id, payment id
 * and signature â€” the same three fields, verified the same way.
 */
export async function verifyPayment(
  razorpayOrderId: string,
  razorpayPaymentId: string,
  razorpaySignature: string,
  idempotencyKey: string = createIdempotencyKey('verify'),
): Promise<Payment> {
  const res = await apiFetch('/api/v1/payments/verify', {
    method: 'POST',
    headers: {
      'Content-Type': 'application/json',
      'Idempotency-Key': idempotencyKey,
    },
    body: JSON.stringify({ razorpayOrderId, razorpayPaymentId, razorpaySignature }),
  });
  return parsePaymentResponse(res);
}

/** Simulates a successful Razorpay checkout â€” no external API or keys required. */
export async function completeDemoPayment(
  order: Payment,
  idempotencyKey?: string,
): Promise<Payment> {
  const checkout = order.demoCheckout;
  if (!checkout) {
    throw new Error('This order cannot be completed in demo mode');
  }
  return verifyPayment(
    order.razorpayOrderId ?? '',
    checkout.paymentId,
    checkout.signature,
    idempotencyKey,
  );
}

