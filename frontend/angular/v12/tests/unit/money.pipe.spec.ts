/**
 * Unit tests for money.pipe.
 *
 * @author Animesh Kumar Dubey
 */
import { MoneyPipe } from '../../src/app/shared/money.pipe';

describe('MoneyPipe', () => {
  const pipe = new MoneyPipe();

  it('formats cents as dollars with thousands separators', () => {
    expect(pipe.transform(123456)).toBe('$1,234.56');
  });

  it('pads small amounts and keeps the sign', () => {
    expect(pipe.transform(5)).toBe('$0.05');
    expect(pipe.transform(-5)).toBe('-$0.05');
  });
});
