import { describe, it, expect, vi } from 'vitest';
import type { ReactNode } from 'react';
import { render, screen } from '@testing-library/react';
import { PropertyCard } from './PropertyCard';
import type { PropertySummary } from '../types/api';

// Only `Link` is needed to render a card; the real router is irrelevant here.
vi.mock('@tanstack/react-router', () => ({
  Link: ({
    to,
    params,
    children,
  }: {
    to: string;
    params?: Record<string, string>;
    children?: ReactNode;
  }) => (
    <a href={to.replace(/\$(\w+)/g, (_m, k: string) => params?.[k] ?? '')}>{children}</a>
  ),
}));

const property = {
  id: 'prop-1',
  title: 'Seaside Villa',
  propertyType: 'VILLA',
  city: 'Goa',
  state: 'Goa',
  country: 'India',
  maxGuests: 4,
  bedrooms: 2,
  beds: 2,
  basePricePerNight: 250000,
  status: 'ACTIVE',
} as PropertySummary;

describe('PropertyCard', () => {
  it('shows the listing title', () => {
    render(<PropertyCard property={property} />);
    expect(screen.getByText('Seaside Villa')).toBeInTheDocument();
  });

  it('shows the city and state', () => {
    render(<PropertyCard property={property} />);
    expect(screen.getByText('Goa, Goa')).toBeInTheDocument();
  });

  it('shows the formatted nightly price', () => {
    render(<PropertyCard property={property} />);
    expect(screen.getByText(/2,500/)).toBeInTheDocument();
  });

  it('shows a human-readable property type', () => {
    render(<PropertyCard property={property} />);
    expect(screen.getByText('VILLA')).toBeInTheDocument();
  });

  it('links to the property detail route', () => {
    render(<PropertyCard property={property} />);
    expect(screen.getByRole('link')).toHaveAttribute('href', '/properties/prop-1');
  });
});
