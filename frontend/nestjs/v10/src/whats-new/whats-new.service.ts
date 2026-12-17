/**
 * Service behind the NestJS 10 demos: feature list, detecting the SWC or tsc
 * builder, Node version check and a counted clock read.
 *
 * @author Animesh Kumar Dubey
 */
import { Inject, Injectable } from '@nestjs/common';
import { readFileSync } from 'fs';
import { CLOCK, Clock } from './clock.module';
import { FEATURES, Feature } from './features';

/** Which compiler produced the code that is running. */
export type Builder = 'swc' | 'tsc' | 'ts-node/ts-jest (no build)' | 'unknown';

/** The demos behind `GET /api/whats-new/*`. */
@Injectable()
export class WhatsNewService {
  private clockReads = 0;

  constructor(@Inject(CLOCK) private readonly clock: Clock) {}

  /** The headline features of the release. */
  features(): { version: string; features: Feature[] } {
    return { version: '10', features: FEATURES };
  }

  /**
   * Proves which builder compiled the running app by reading this very file:
   * SWC emits its decorator helper as `_ts_decorate(...)`, tsc as
   * `__decorate(...)`. Under Jest the file is still TypeScript.
   */
  builder(file: string = __filename): { builder: Builder } {
    if (file.endsWith('.ts')) return { builder: 'ts-node/ts-jest (no build)' };
    const code = readFileSync(file, 'utf8');
    if (code.includes('_ts_decorate(')) return { builder: 'swc' };
    if (code.includes('__decorate(')) return { builder: 'tsc' };
    return { builder: 'unknown' };
  }

  /** The Node.js running the app, and whether it meets Nest 10's minimum (16). */
  runtime(version: string = process.versions.node): { node: string; nodeMajor: number; meetsMinimum: boolean } {
    const nodeMajor = Number(version.split('.')[0]);
    return { node: version, nodeMajor, meetsMinimum: nodeMajor >= 16 };
  }

  /**
   * A deliberately "expensive" reading: the counter shows how often the
   * handler really ran, so a cached response is easy to spot.
   */
  readClock(): { computedAt: string; reads: number } {
    this.clockReads += 1;
    return { computedAt: this.clock().toISOString(), reads: this.clockReads };
  }
}
