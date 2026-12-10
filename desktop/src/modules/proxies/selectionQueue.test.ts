import { describe, expect, it } from 'bun:test';
import { SelectionQueue } from './selectionQueue';

describe('SelectionQueue', () => {
  it('starts idle with initial committed value', () => {
    const q = new SelectionQueue('HK-01');
    expect(q.running()).toBe(false);
    expect(q.shown()).toBe('HK-01');
  });

  it('handles single successful selection', () => {
    const q = new SelectionQueue('HK-01');
    expect(q.choose('JP-01')).toBe('JP-01');
    expect(q.running()).toBe(true);
    expect(q.shown()).toBe('JP-01');

    expect(q.complete('JP-01', true)).toBeNull();
    expect(q.running()).toBe(false);
    expect(q.shown()).toBe('JP-01');
  });

  it('rolls back shown value to committed on error', () => {
    const q = new SelectionQueue('HK-01');
    expect(q.choose('US-01')).toBe('US-01');
    expect(q.shown()).toBe('US-01');

    expect(q.complete('US-01', false)).toBeNull();
    expect(q.running()).toBe(false);
    expect(q.shown()).toBe('HK-01');
  });

  it('coalesces rapid multi-clicks while an operation is in-flight', () => {
    const q = new SelectionQueue('HK-01');
    expect(q.choose('JP-01')).toBe('JP-01');
    expect(q.choose('SG-01')).toBeNull();
    expect(q.choose('US-01')).toBeNull();
    expect(q.shown()).toBe('US-01');
    expect(q.running()).toBe(true);

    // First completes -> dispatches only latest queued ('US-01')
    expect(q.complete('JP-01', true)).toBe('US-01');
    expect(q.running()).toBe(true);
    expect(q.shown()).toBe('US-01');

    // Second fails -> rolls back to last committed ('JP-01')
    expect(q.complete('US-01', false)).toBeNull();
    expect(q.running()).toBe(false);
    expect(q.shown()).toBe('JP-01');
  });
});
