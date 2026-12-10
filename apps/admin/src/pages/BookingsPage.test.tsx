import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest';
import { render, screen, waitFor } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { BookingsPage } from './BookingsPage';

const booking = {
  id: 'b1',
  propertyTitle: 'Beach House',
  propertyCity: 'Goa',
  guestFirstName: 'Ada',
  guestLastName: 'Lovelace',
  hostFirstName: 'Grace',
  hostLastName: 'Hopper',
  checkInDate: '2026-07-01',
  checkOutDate: '2026-07-05',
  status: 'CONFIRMED',
  priceBreakdown: { totalAmountInr: '12500.00' },
};

function renderPage() {
  const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return render(
    <QueryClientProvider client={queryClient}>
      <BookingsPage />
    </QueryClientProvider>,
  );
}

function okResponse(body: unknown) {
  return new Response(JSON.stringify(body), {
    status: 200,
    headers: { 'Content-Type': 'application/json' },
  });
}

function bookingsResponse(rows: unknown[]) {
  return okResponse({
    success: true,
    data: { content: rows, totalElements: rows.length, totalPages: 1, number: 0 },
  });
}

describe('BookingsPage', () => {
  beforeEach(() => {
    vi.stubGlobal('fetch', vi.fn().mockImplementation(async () => bookingsResponse([booking])));
  });

  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it('shows a loading state first', () => {
    renderPage();
    expect(screen.getByText('Loading bookings…')).toBeInTheDocument();
  });

  it('renders the table headings', async () => {
    renderPage();
    await screen.findByText('Beach House');
    for (const heading of ['Property', 'Guest', 'Host', 'Dates', 'Status', 'Total']) {
      expect(screen.getByRole('columnheader', { name: heading })).toBeInTheDocument();
    }
  });

  it('renders the booking rows returned by the API', async () => {
    renderPage();
    expect(await screen.findByText('Beach House')).toBeInTheDocument();
    expect(screen.getByText('Ada Lovelace')).toBeInTheDocument();
    expect(screen.getByText('Grace Hopper')).toBeInTheDocument();
    expect(screen.getByText('2026-07-01 → 2026-07-05')).toBeInTheDocument();
    expect(screen.getByText('CONFIRMED')).toBeInTheDocument();
    expect(screen.getByText('₹12500.00')).toBeInTheDocument();
  });

  it('shows a dash when a booking has no total', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn().mockImplementation(async () =>
        bookingsResponse([{ ...booking, id: 'b2', priceBreakdown: undefined }]),
      ),
    );
    renderPage();

    expect(await screen.findByText('—')).toBeInTheDocument();
  });

  it('requests the paginated admin bookings endpoint', async () => {
    renderPage();
    await waitFor(() => {
      const calledUrl = (globalThis.fetch as ReturnType<typeof vi.fn>).mock.calls[0][0] as string;
      expect(calledUrl).toContain('/api/v1/admin/bookings');
    });
  });

  it('shows an error message when the request fails', async () => {
    vi.stubGlobal('fetch', vi.fn().mockImplementation(async () => new Response('{}', { status: 500 })));
    renderPage();

    expect(await screen.findByText('Failed to load bookings.')).toBeInTheDocument();
  });
});
