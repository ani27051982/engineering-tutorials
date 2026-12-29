/**
 * Unit tests for common.
 *
 * @author Animesh Kumar Dubey
 */
import { BadRequestException } from '@nestjs/common';
import { asBadRequest } from '../../src/common/logic-errors';
import { HealthController } from '../../src/health/health.controller';

describe('asBadRequest (unit)', () => {
  it('returns the value when the logic succeeds', () => {
    expect(asBadRequest(() => 42)).toBe(42);
  });

  it('maps the logic Error to a 400 with the same message', () => {
    expect(() =>
      asBadRequest(() => {
        throw new Error('Title is required');
      }),
    ).toThrow(new BadRequestException('Title is required'));
  });

  it('leaves a bug (TypeError and friends) alone, so it stays a 500', () => {
    expect(() => asBadRequest(() => (null as unknown as string).trim())).toThrow(TypeError);
  });

  it('rethrows non-Error values untouched', () => {
    expect(() =>
      asBadRequest(() => {
        throw 'boom';
      }),
    ).toThrow('boom');
  });
});

describe('HealthController (unit)', () => {
  it('reports ok', () => {
    expect(new HealthController().check()).toEqual({ status: 'ok' });
  });
});
