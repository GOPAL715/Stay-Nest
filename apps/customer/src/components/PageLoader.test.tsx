import { describe, it, expect } from 'vitest';
import { render, screen } from '@testing-library/react';
import { PageLoader } from './PageLoader';

describe('PageLoader', () => {
  it('shows a default loading message', () => {
    render(<PageLoader />);
    expect(screen.getByText('Loading…')).toBeInTheDocument();
  });

  it('shows a custom loading message', () => {
    render(<PageLoader message="Loading properties…" />);
    expect(screen.getByText('Loading properties…')).toBeInTheDocument();
  });

  it('hides the animated spinner from assistive technology', () => {
    const { container } = render(<PageLoader />);
    expect(container.querySelector('[aria-hidden="true"]')).toBeInTheDocument();
  });
});
