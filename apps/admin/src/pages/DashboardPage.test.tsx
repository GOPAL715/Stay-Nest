import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest';
import { render, screen, waitFor } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { DashboardPage } from './DashboardPage';

vi.mock('../components/RevenueChart', () => ({
  RevenueChart: () => null,
}));

const kpis = {
  activeListings: 42,
  bookingsThisMonth: 17,
  pendingModeration: 3,
  platformRevenuePaise: 12345600,
  platformRevenueInr: '123456.00',
};

function renderPage() {
  const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return render(
    <QueryClientProvider client={queryClient}>
      <DashboardPage />
    </QueryClientProvider>,
  );
}

function okResponse(body: unknown) {
  return new Response(JSON.stringify(body), {
    status: 200,
    headers: { 'Content-Type': 'application/json' },
  });
}

describe('DashboardPage', () => {
  beforeEach(() => {
    vi.stubGlobal('fetch', vi.fn().mockImplementation(async () => okResponse({ success: true, data: kpis })));
  });

  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it('shows a loading state first', () => {
    renderPage();
    expect(screen.getByText('Loading dashboard…')).toBeInTheDocument();
  });

  it('renders the KPI card labels', async () => {
    renderPage();
    expect(await screen.findByText('Active Listings')).toBeInTheDocument();
    expect(screen.getByText('Bookings This Month')).toBeInTheDocument();
    expect(screen.getByText('Pending Moderation')).toBeInTheDocument();
    expect(screen.getByText('Revenue (INR)')).toBeInTheDocument();
  });

  it('renders the KPI values from the API', async () => {
    renderPage();
    expect(await screen.findByText('42')).toBeInTheDocument();
    expect(screen.getByText('17')).toBeInTheDocument();
    expect(screen.getByText('3')).toBeInTheDocument();
    expect(screen.getByText('₹123456.00')).toBeInTheDocument();
  });

  it('requests the admin KPI endpoint', async () => {
    renderPage();
    await waitFor(() => {
      const calledUrl = (globalThis.fetch as ReturnType<typeof vi.fn>).mock.calls[0][0] as string;
      expect(calledUrl).toContain('/api/v1/admin/analytics/kpis');
    });
  });

  it('shows an error message when the request fails', async () => {
    vi.stubGlobal('fetch', vi.fn().mockImplementation(async () => new Response('{}', { status: 500 })));
    renderPage();

    expect(await screen.findByText('Could not load dashboard data.')).toBeInTheDocument();
  });
});
