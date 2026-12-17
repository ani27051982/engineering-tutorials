/**
 * Unit tests for whats-new.service.
 *
 * @author Animesh Kumar Dubey
 */
import { ConsoleLogger } from '@nestjs/common';
import { WhatsNewService } from '../../src/whats-new/whats-new.service';

describe('WhatsNewService (unit)', () => {
  const fixedClock = () => new Date('2026-11-10T09:00:00.000Z');
  const service = new WhatsNewService(fixedClock);

  afterEach(() => jest.restoreAllMocks());

  it('lists the Nest 11 headline features, each with a summary', () => {
    const { version, features } = service.features();
    expect(version).toBe('11');
    expect(features.map((f) => f.id)).toEqual(
      expect.arrayContaining(['express-5', 'json-logging', 'parse-date-pipe', 'cache-manager-keyv', 'faster-startup', 'node-20']),
    );
    features.forEach((f) => expect(f.summary.length).toBeGreaterThan(20));
  });

  it('joins the wildcard segments Express 5 hands over', () => {
    expect(service.docsPage(['guide', 'getting-started'])).toEqual({ segments: ['guide', 'getting-started'], path: 'guide/getting-started' });
  });

  it('captures the JSON line the logger printed', () => {
    const write = jest.spyOn(process.stdout, 'write').mockImplementation(() => true);
    const { line, parsed } = service.jsonLog('hello');
    expect(parsed).toMatchObject({ level: 'log', context: 'WhatsNew', message: 'hello', pid: process.pid });
    expect(write).toHaveBeenCalledWith(`${line}\n`);
  });

  it('checks the Node.js major against the minimum of 20', () => {
    expect(service.runtime('18.20.8')).toEqual({ node: '18.20.8', nodeMajor: 18, meetsMinimum: false });
    expect(service.runtime('22.0.0').meetsMinimum).toBe(true);
    expect(service.runtime().meetsMinimum).toBe(true);
  });

  it('counts every real clock read', () => {
    expect(service.readClock()).toEqual({ computedAt: '2026-11-10T09:00:00.000Z', reads: 1 });
    expect(service.readClock().reads).toBe(2);
  });
});

/** The Nest 11 option itself, without the demo wrapper. */
describe('ConsoleLogger({ json: true }) (unit)', () => {
  afterEach(() => jest.restoreAllMocks());

  it('writes one parseable JSON object per line', () => {
    const write = jest.spyOn(process.stdout, 'write').mockImplementation(() => true);
    new ConsoleLogger('Orders', { json: true, colors: false }).warn({ orderId: 1001, status: 'refunded' });
    const line = String(write.mock.calls[0][0]);
    expect(line.endsWith('\n')).toBe(true);
    expect(JSON.parse(line)).toMatchObject({ level: 'warn', context: 'Orders', message: { orderId: 1001, status: 'refunded' } });
  });

  it('sends errors to stderr, still as JSON', () => {
    const write = jest.spyOn(process.stderr, 'write').mockImplementation(() => true);
    new ConsoleLogger('Orders', { json: true, colors: false }).error('Payment provider timed out');
    expect(JSON.parse(String(write.mock.calls[0][0]))).toMatchObject({ level: 'error', context: 'Orders', message: 'Payment provider timed out' });
  });
});
