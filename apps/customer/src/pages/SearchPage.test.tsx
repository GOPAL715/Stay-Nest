import { describe, it, expect, vi, beforeEach } from 'vitest';
import type { ReactNode } from 'react';
import { render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { SearchPage } from './SearchPage';

// Leaflet needs a real browser; the map is out of scope for these tests, so the
// component boundary is stubbed instead of mocking the whole app.
vi.mock('../components/PropertyMap', () => ({
  PropertyMap: () => <div data-testid="property-map" />,
}));

vi.mock('@tanstack/react-router', () => ({
  Link: ({ children }: { children?: ReactNode }) => <a href="/properties/1">{children}</a>,
}));

function makePage(properties: unknown[]) {
  return {
    success: true,
    message: 'ok',
    data: { content: properties, totalElements: properties.length, totalPages: 1, number: 0, size: 12 },
  };
}

const listings = [
  {
    id: 'p1',
    title: 'Beach House',
    propertyType: 'HOUSE',
    city: 'Goa',
    state: 'Goa',
    country: 'India',
    maxGuests: 2,
    bedrooms: 1,
    beds: 1,
    basePricePerNight: 300000,
    status: 'ACTIVE',
  },
];

function renderPage() {
  const queryClient = new QueryClient({
    defaultOptions: { queries: { retry: false, staleTime: 0 } },
  });
  return render(
    <QueryClientProvider client={queryClient}>
      <SearchPage />
    </QueryClientProvider>,
  );
}

function okResponse(body: unknown) {
  return new Response(JSON.stringify(body), {
    status: 200,
    headers: { 'Content-Type': 'application/json' },
  });
}

describe('SearchPage', () => {
  let fetchMock: ReturnType<typeof vi.fn>;

  beforeEach(() => {
    // A Response body can only be read once, so every call gets a fresh one.
    fetchMock = vi.fn().mockImplementation(async () => okResponse(makePage(listings)));
    vi.stubGlobal('fetch', fetchMock);
  });

  it('renders the search heading and filters', async () => {
    renderPage();
    expect(screen.getByRole('heading', { name: /search properties/i })).toBeInTheDocument();
    await waitFor(() => expect(screen.getByText('Beach House')).toBeInTheDocument());
  });

  it('shows the number of matching properties', async () => {
    renderPage();
    expect(await screen.findByText(/1 property found/)).toBeInTheDocument();
  });

  it('sends the entered city as a query parameter', async () => {
    const user = userEvent.setup();
    renderPage();
    await screen.findByText('Beach House');

    await user.type(screen.getByPlaceholderText(/e\.g\. Bangalore/i), 'Goa');
    await user.click(screen.getByRole('button', { name: /search/i }));

    await waitFor(() => {
      const calledUrl = fetchMock.mock.calls.at(-1)?.[0] as string;
      expect(calledUrl).toContain('city=Goa');
    });
  });

  it('shows an empty state when no listings match', async () => {
    fetchMock.mockImplementation(async () => okResponse(makePage([])));
    renderPage();

    expect(await screen.findByText('No properties found')).toBeInTheDocument();
  });

  it('mentions the searched city in the empty state', async () => {
    fetchMock.mockImplementation(async () => okResponse(makePage([])));
    const user = userEvent.setup();
    renderPage();

    await user.type(screen.getByPlaceholderText(/e\.g\. Bangalore/i), 'Atlantis');
    await user.click(screen.getByRole('button', { name: /search/i }));

    expect(await screen.findByText(/No active listings matched "Atlantis"/)).toBeInTheDocument();
  });

  it('shows an error message when the request fails', async () => {
    fetchMock.mockImplementation(async () => new Response('{}', { status: 500 }));
    renderPage();

    expect(await screen.findByText('Failed to load properties')).toBeInTheDocument();
  });
});
