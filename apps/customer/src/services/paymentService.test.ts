import { describe, it, expect, beforeEach, afterEach, vi } from 'vitest';
import {
  createIdempotencyKey,
  createPaymentOrder,
  completeDemoPayment,
  fetchPaymentForBooking,
  verifyPayment,
} from './paymentService';
import type { Payment } from '../types/api';

function jsonResponse(body: unknown, status = 200) {
  return new Response(JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  });
}

const demoOrder: Payment = {
  id: 'p1',
  bookingId: 'b1',
  razorpayOrderId: 'order_demo_abc',
  razorpayPaymentId: null,
  amount: 500000,
  currency: 'INR',
  status: 'CREATED',
  createdAt: '2026-01-01T00:00:00Z',
  demoCheckout: { paymentId: 'pay_demo_abc', signature: 'sig-abc' },
};

function headerOf(call: [string, RequestInit], name: string): string | null {
  return new Headers(call[1].headers).get(name);
}

describe('paymentService', () => {
  beforeEach(() => {
    vi.unstubAllGlobals();
  });

  afterEach(() => {
    vi.unstubAllGlobals();
  });

  // ── Idempotency ────────────────────────────────────────────────────────────

  it('sends an Idempotency-Key when creating an order', async () => {
    const fetchMock = vi.fn().mockResolvedValue(jsonResponse({ success: true, data: demoOrder }));
    vi.stubGlobal('fetch', fetchMock);

    await createPaymentOrder('b1', 'key-1');

    const call = fetchMock.mock.calls[0] as [string, RequestInit];
    expect(call[0]).toContain('/api/v1/payments/orders');
    expect(headerOf(call, 'Idempotency-Key')).toBe('key-1');
  });

  it('generates a distinct key per call when the caller supplies none', () => {
    const a = createIdempotencyKey('order');
    const b = createIdempotencyKey('order');
    expect(a).not.toBe(b);
    expect(a).toMatch(/^order-/);
  });

  it('reuses the caller-supplied key so a retry is deduplicated', async () => {
    // A fresh Response per call: a Response body can only be read once.
    const fetchMock = vi
      .fn()
      .mockImplementation(async () => jsonResponse({ success: true, data: demoOrder }));
    vi.stubGlobal('fetch', fetchMock);

    await createPaymentOrder('b1', 'stable-key');
    await createPaymentOrder('b1', 'stable-key');

    // Same key both times: the server can return the original order.
    const first = headerOf(fetchMock.mock.calls[0] as [string, RequestInit], 'Idempotency-Key');
    const second = headerOf(fetchMock.mock.calls[1] as [string, RequestInit], 'Idempotency-Key');
    expect(first).toBe('stable-key');
    expect(second).toBe('stable-key');
  });

  it('sends an Idempotency-Key when verifying', async () => {
    const fetchMock = vi
      .fn()
      .mockResolvedValue(jsonResponse({ success: true, data: { ...demoOrder, status: 'PAID' } }));
    vi.stubGlobal('fetch', fetchMock);

    await verifyPayment('order_demo_abc', 'pay_demo_abc', 'sig', 'verify-key');

    const call = fetchMock.mock.calls[0] as [string, RequestInit];
    expect(call[0]).toContain('/api/v1/payments/verify');
    expect(headerOf(call, 'Idempotency-Key')).toBe('verify-key');
  });

  // ── The client never supplies the amount ───────────────────────────────────

  it('sends only the booking id — never an amount', async () => {
    const fetchMock = vi.fn().mockResolvedValue(jsonResponse({ success: true, data: demoOrder }));
    vi.stubGlobal('fetch', fetchMock);

    await createPaymentOrder('b1', 'k');

    const body = JSON.parse((fetchMock.mock.calls[0][1] as RequestInit).body as string);
    // The server derives the amount from the booking; accepting one from the
    // client would let a tampered request change what is charged.
    expect(Object.keys(body)).toEqual(['bookingId']);
    expect(body).not.toHaveProperty('amount');
  });

  // ── Demo checkout echoes the server-issued identifiers ─────────────────────

  it('completes a demo payment using the identifiers the server issued', async () => {
    const fetchMock = vi
      .fn()
      .mockResolvedValue(jsonResponse({ success: true, data: { ...demoOrder, status: 'PAID' } }));
    vi.stubGlobal('fetch', fetchMock);

    await completeDemoPayment(demoOrder, 'k');

    const call = fetchMock.mock.calls[0] as [string, RequestInit];
    const body = JSON.parse(call[1].body as string);
    expect(body).toEqual({
      razorpayOrderId: 'order_demo_abc',
      razorpayPaymentId: 'pay_demo_abc',
      razorpaySignature: 'sig-abc',
    });
    // The client never invents a signature of its own.
    expect(body.razorpaySignature).not.toBe('demo_signature');
  });

  it('refuses to complete an order that carries no demo checkout', async () => {
    vi.stubGlobal('fetch', vi.fn());
    await expect(completeDemoPayment({ ...demoOrder, demoCheckout: null })).rejects.toThrow(
      /cannot be completed/i,
    );
  });

  // ── Reads ──────────────────────────────────────────────────────────────────

  it('returns null when a booking has no payment yet', async () => {
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue(jsonResponse({ success: true, data: null })));
    await expect(fetchPaymentForBooking('b1')).resolves.toBeNull();
  });

  it('surfaces the server message when an order is refused', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn().mockResolvedValue(
        jsonResponse({ success: false, message: 'This booking has already been paid' }, 409),
      ),
    );
    await expect(createPaymentOrder('b1', 'k')).rejects.toThrow(/already been paid/);
  });

  it('never sends a provider secret', async () => {
    const fetchMock = vi.fn().mockResolvedValue(jsonResponse({ success: true, data: demoOrder }));
    vi.stubGlobal('fetch', fetchMock);

    await createPaymentOrder('b1', 'k');

    const call = fetchMock.mock.calls[0] as [string, RequestInit];
    const headers = new Headers(call[1].headers);
    // The Razorpay secret key must never be present in a browser request.
    expect([...headers.keys()].map((h) => h.toLowerCase())).not.toContain('authorization');
    expect(JSON.stringify(call[1].body ?? '')).not.toMatch(/secret|RAZORPAY_KEY/);
  });
});
