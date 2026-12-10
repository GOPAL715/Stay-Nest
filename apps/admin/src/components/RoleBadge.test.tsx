import { describe, it, expect } from 'vitest';
import { render, screen } from '@testing-library/react';
import { RoleBadge } from './RoleBadge';

describe('RoleBadge', () => {
  it.each([
    ['GUEST', 'Guest'],
    ['HOST', 'Host'],
    ['SUPER_ADMIN', 'Admin'],
    ['PROPERTY_MANAGER', 'Property Manager'],
    ['SUPPORT_AGENT', 'Support Agent'],
  ])('renders a friendly label for %s', (role, label) => {
    render(<RoleBadge role={role} />);
    expect(screen.getByText(label)).toBeInTheDocument();
  });

  it('falls back to a readable label for an unknown role', () => {
    render(<RoleBadge role="NEW_ROLE" />);
    expect(screen.getByText('NEW ROLE')).toBeInTheDocument();
  });
});
