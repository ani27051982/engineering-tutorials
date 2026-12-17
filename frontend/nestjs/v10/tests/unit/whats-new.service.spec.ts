/**
 * Unit tests for whats-new.service.
 *
 * @author Animesh Kumar Dubey
 */
import { mkdtempSync, writeFileSync } from 'fs';
import { tmpdir } from 'os';
import { join } from 'path';
import { WhatsNewService } from '../../src/whats-new/whats-new.service';

describe('WhatsNewService (unit)', () => {
  const fixedClock = () => new Date('2026-11-10T09:00:00.000Z');
  const service = new WhatsNewService(fixedClock);
  const dir = mkdtempSync(join(tmpdir(), 'nest10-builder-'));
  const compiled = (name: string, code: string) => {
    const file = join(dir, name);
    writeFileSync(file, code);
    return file;
  };

  it('lists the Nest 10 headline features, each with a summary', () => {
    const { version, features } = service.features();
    expect(version).toBe('10');
    expect(features.map((f) => f.id)).toEqual(
      expect.arrayContaining(['swc-builder', 'cache-manager-package', 'override-module', 'requirements', 'redis-wildcards']),
    );
    features.forEach((f) => expect(f.summary.length).toBeGreaterThan(20));
  });

  it('tells SWC output from tsc output by the decorator helper', () => {
    expect(service.builder(compiled('swc.js', 'X = _ts_decorate([Injectable()], X);')).builder).toBe('swc');
    expect(service.builder(compiled('tsc.js', 'X = __decorate([Injectable()], X);')).builder).toBe('tsc');
    expect(service.builder(compiled('plain.js', 'module.exports = 1;')).builder).toBe('unknown');
    expect(service.builder().builder).toBe('ts-node/ts-jest (no build)');
  });

  it('checks the Node.js major against the minimum of 16', () => {
    expect(service.runtime('14.21.3')).toEqual({ node: '14.21.3', nodeMajor: 14, meetsMinimum: false });
    expect(service.runtime('20.19.5').meetsMinimum).toBe(true);
    expect(service.runtime().meetsMinimum).toBe(true);
  });

  it('counts every real clock read', () => {
    expect(service.readClock()).toEqual({ computedAt: '2026-11-10T09:00:00.000Z', reads: 1 });
    expect(service.readClock().reads).toBe(2);
  });
});
