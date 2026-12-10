import { describe, it, expect, beforeEach, afterEach, vi } from 'vitest';
import {
  fieldErrorsFromApi,
  formatApiErrorMessage,
  minCheckInDate,
  minCheckOutDate,
} from './apiError';

describe('fieldErrorsFromApi', () => {
  it('maps field errors to a record keyed by field', () => {
    expect(
      fieldErrorsFromApi([
        { field: 'email', message: 'Email already used' },
        { field: 'password', message: 'Too short' },
      ]),
    ).toEqual({ email: 'Email already used', password: 'Too short' });
  });

  it('returns an empty object when there are no errors', () => {
    expect(fieldErrorsFromApi(undefined)).toEqual({});
    expect(fieldErrorsFromApi([])).toEqual({});
  });
});

describe('formatApiErrorMessage', () => {
  it('joins multiple field messages', () => {
    expect(
      formatApiErrorMessage({
        message: 'Validation failed',
        errors: [{ field: 'email', message: 'Email already used' }],
      }),
    ).toBe('Email already used');
  });

  it('falls back to the top-level message', () => {
    expect(formatApiErrorMessage({ message: 'Something broke' })).toBe('Something broke');
  });

  it('falls back to a generic message when none is supplied', () => {
    expect(formatApiErrorMessage({ message: '' })).toBe('Something went wrong');
  });
});

describe('booking date minimums', () => {
  beforeEach(() => {
    vi.useFakeTimers();
    vi.setSystemTime(new Date('2026-06-15T09:00:00Z'));
  });

  afterEach(() => {
    vi.useRealTimers();
  });

  it('defaults check-in to tomorrow', () => {
    expect(minCheckInDate()).toBe('2026-06-16');
  });

  it('defaults check-out to tomorrow when no check-in is chosen', () => {
    expect(minCheckOutDate('')).toBe('2026-06-16');
  });

  it('returns the day after the selected check-in', () => {
    expect(minCheckOutDate('2026-07-04')).toBe('2026-07-05');
  });

  it('rolls over month boundaries', () => {
    expect(minCheckOutDate('2026-06-30')).toBe('2026-07-01');
  });

  it('rolls over year boundaries', () => {
    expect(minCheckOutDate('2026-12-31')).toBe('2027-01-01');
  });
});
