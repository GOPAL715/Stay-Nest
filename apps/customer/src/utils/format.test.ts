import { describe, it, expect } from 'vitest';
import { formatPaise, formatDate } from './format';

describe('formatPaise', () => {
  it('renders paise as whole rupees', () => {
    expect(formatPaise(150000)).toContain('1,500');
  });

  it('formats zero without throwing', () => {
    expect(formatPaise(0)).toContain('0');
  });
});

describe('formatDate', () => {
  it('formats an ISO date for display', () => {
    expect(formatDate('2026-03-15')).toBe('15 Mar 2026');
  });
});
