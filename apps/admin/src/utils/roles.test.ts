import { describe, it, expect } from 'vitest';
import { hasRole, navItemsForRole, NAV_ITEMS, STAFF_ROLES } from './roles';

describe('hasRole', () => {
  it('allows a matching role', () => {
    expect(hasRole('SUPER_ADMIN', ['SUPER_ADMIN'])).toBe(true);
  });

  it('rejects a non-matching role', () => {
    expect(hasRole('GUEST', ['SUPER_ADMIN'])).toBe(false);
  });

  it('rejects an undefined role', () => {
    expect(hasRole(undefined, ['SUPER_ADMIN'])).toBe(false);
  });
});

describe('navItemsForRole', () => {
  it('returns nothing when there is no role', () => {
    expect(navItemsForRole(undefined)).toEqual([]);
  });

  it('gives a super admin every navigation item', () => {
    expect(navItemsForRole('SUPER_ADMIN')).toHaveLength(NAV_ITEMS.length);
  });

  it('hides Create Admin and Config from a property manager', () => {
    const labels = navItemsForRole('PROPERTY_MANAGER').map((i) => i.label);
    expect(labels).not.toContain('Create Admin');
    expect(labels).not.toContain('Config');
    expect(labels).toContain('Listing Approval');
  });

  it('shows Bookings to a support agent but not listing approval', () => {
    const labels = navItemsForRole('SUPPORT_AGENT').map((i) => i.label);
    expect(labels).toContain('Bookings');
    expect(labels).not.toContain('Listing Approval');
  });

  it('shows nothing to a guest', () => {
    expect(navItemsForRole('GUEST')).toEqual([]);
  });

  it('always includes the dashboard for staff roles', () => {
    for (const role of STAFF_ROLES) {
      expect(navItemsForRole(role).map((i) => i.label)).toContain('Dashboard');
    }
  });
});
