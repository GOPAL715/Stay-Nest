import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest';
import { render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import type { ReactNode } from 'react';
import { TripBookingCard } from './TripBookingCard';
import type { Booking, Payment } from '../types/api';

vi.mock('@tanstack/react-router', () => ({
  Link: ({ children, params }: { children?: ReactNode; params?: Record<string, string> }) => (
    <a href={`/${params?.propertyId ?? ''}`}>{children}</a>
  ),
  useNavigate: () => vi.fn(),
}));

const createPaymentOrder = vi.fn();
const completeDemoPayment = vi.fn();
const fetchPaymentForBooking = vi.fn();

vi.mock('../services/paymentService', async () => {
  const actual = await vi.importActual<typeof import('../services/paymentService')>(
    '../services/paymentService',
  );
  return {
    ...actual,
    createPaymentOrder: (...args: unknown[]) => createPaymentOrder(...args),
    completeDemoPayment: (...args: unknown[]) => completeDemoPayment(...args),
    fetchPaymentForBooking: (...args: unknown[]) => fetchPaymentForBooking(...args),
  };
});

const booking = {
  id: 'b1',
  propertyId: 'p1',
  propertyTitle: 'Concurrency Villa',
  hostId: 'h1',
  hostFirstName: 'Ada',
  hostLastName: 'L',
  guestId: 'g1',
  guestFirstName: 'Grace',
  guestLastName: 'H',
  checkInDate: '2031-03-01',
  checkOutDate: '2031-03-05',
  numGuests: 2,
  numNights: 4,
  status: 'CONFIRMED',
  createdAt: '2026-01-01T00:00:00Z',
  cancellationPolicy: 'FLEXIBLE',
  priceBreakdown: {
    nightlyRate: 100000,
    numNights: 4,
    cleaningFee: 0,
    serviceFee: 0,
    taxes: 0,
    discount: 0,
    totalAmount: 500000,
  },
} as unknown as Booking;

const demoOrder: Payment = {
  id: 'p1',
  bookingId: 'b1',
  razorpayOrderId: 'order_demo_1',
  razorpayPaymentId: null,
  amount: 500000,
  currency: 'INR',
  status: 'CREATED',
  createdAt: '2026-01-01T00:00:00Z',
  demoCheckout: { paymentId: 'pay_demo_1', signature: 'sig' },
};

function renderCard() {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false, gcTime: 0 } } });
  return render(
    <QueryClientProvider client={client}>
      <TripBookingCard booking={booking} />
    </QueryClientProvider>,
  );
}

describe('TripBookingCard payment', () => {
  beforeEach(() => {
    createPaymentOrder.mockReset();
    completeDemoPayment.mockReset();
    fetchPaymentForBooking.mockReset();
    fetchPaymentForBooking.mockResolvedValue(null);
  });

  afterEach(() => {
    vi.restoreAllMocks();
  });

  it('does not create a second order when the pay button is double-clicked', async () => {
    const user = userEvent.setup();
    // A deferred promise keeps the first request in flight while the second
    // click is dispatched, which is exactly the window a guard must cover.
    let release: () => void = () => {};
    const gate = new Promise<Payment>((resolve) => {
      release = () => resolve(demoOrder);
    });
    createPaymentOrder.mockReturnValue(gate);

    renderCard();
    const payButton = await screen.findByRole('button', { name: /pay/i });

    // Two rapid clicks: only the first may reach the API.
    await user.click(payButton);
    await user.click(payButton);

    release();
    await waitFor(() => expect(createPaymentOrder).toHaveBeenCalled());
    expect(createPaymentOrder).toHaveBeenCalledTimes(1);
  });

  it('uses a fresh idempotency key after a failed attempt', async () => {
    const user = userEvent.setup();
    createPaymentOrder.mockRejectedValue(new Error('Provider unavailable'));

    renderCard();
    const payButton = await screen.findByRole('button', { name: /pay/i });

    await user.click(payButton);
    await waitFor(() => expect(createPaymentOrder).toHaveBeenCalled());
    await user.click(payButton);
    await waitFor(() => expect(createPaymentOrder).toHaveBeenCalledTimes(2));

    const firstKey = createPaymentOrder.mock.calls[0][1];
    const secondKey = createPaymentOrder.mock.calls[1][1];
    expect(firstKey).toBeTruthy();
    // A spent key must not be reused, or a genuine retry would be swallowed.
    expect(secondKey).not.toBe(firstKey);
  });

  it('surfaces the server message when payment is refused', async () => {
    const user = userEvent.setup();
    createPaymentOrder.mockRejectedValue(new Error('This booking has already been paid'));

    renderCard();
    await user.click(await screen.findByRole('button', { name: /pay/i }));

    expect(await screen.findByText('This booking has already been paid')).toBeInTheDocument();
  });

  it('displays the server-confirmed payment status, not a local guess', async () => {
    createPaymentOrder.mockResolvedValue(demoOrder);
    // The server reports PAID; the UI must reflect that rather than assuming
    // success merely because a checkout call resolved.
    fetchPaymentForBooking.mockResolvedValue({
      ...demoOrder,
      status: 'PAID',
      razorpayPaymentId: 'pay_demo_1',
    });

    renderCard();
    expect(await screen.findByText(/Paid \(demo\)/i)).toBeInTheDocument();
    expect(await screen.findByText(/Demo payment received/i)).toBeInTheDocument();

    // The pay button is gone because the SERVER says the payment is complete,
    // so the guest cannot start a second charge from this card.
    await waitFor(() => {
      expect(screen.queryByRole('button', { name: /^pay/i })).not.toBeInTheDocument();
    });
  });
});
