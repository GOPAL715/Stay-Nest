import { describe, it, expect } from 'vitest';
import { isStaffRole, listingApprovalUrl } from './roles';

describe('isStaffRole', () => {
  it.each(['SUPER_ADMIN', 'PROPERTY_MANAGER', 'SUPPORT_AGENT'])(
    'treats %s as a staff role',
    (role) => {
      expect(isStaffRole(role)).toBe(true);
    },
  );

  it.each(['GUEST', 'HOST'])('treats %s as a non-staff role', (role) => {
    expect(isStaffRole(role)).toBe(false);
  });

  it('returns false for an undefined role', () => {
    expect(isStaffRole(undefined)).toBe(false);
  });
});

describe('listingApprovalUrl', () => {
  it('points at the admin listings path', () => {
    expect(listingApprovalUrl()).toMatch(/\/listings$/);
  });
});
