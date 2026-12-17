/**
 * Service behind the NestJS 11 demos: feature list, wildcard path segments, a
 * captured JSON log line, Node version check and clock reads.
 *
 * @author Animesh Kumar Dubey
 */
import { Inject, Injectable } from '@nestjs/common';
import { CLOCK, Clock } from './clock.module';
import { FEATURES, Feature } from './features';
import { CapturingJsonLogger, JsonLogLine } from './json-log';

/** The demos behind `GET /api/whats-new/*`. */
@Injectable()
export class WhatsNewService {
  private clockReads = 0;

  constructor(@Inject(CLOCK) private readonly clock: Clock) {}

  /** The headline features of the release. */
  features(): { version: string; features: Feature[] } {
    return { version: '11', features: FEATURES };
  }

  /**
   * Express 5 hands a named wildcard (`*path`) to the handler as an array
   * of the URL segments it matched.
   */
  docsPage(segments: string[]): { segments: string[]; path: string } {
    return { segments, path: segments.join('/') };
  }

  /** Logs one message as JSON and returns the line that was printed, parsed. */
  jsonLog(message: string): { line: string; parsed: JsonLogLine } {
    const logger = new CapturingJsonLogger('WhatsNew');
    logger.log(message);
    const line = logger.lastLine as string;
    return { line, parsed: JSON.parse(line) as JsonLogLine };
  }

  /** The Node.js running the app, and whether it meets Nest 11's minimum (20). */
  runtime(version: string = process.versions.node): { node: string; nodeMajor: number; meetsMinimum: boolean } {
    const nodeMajor = Number(version.split('.')[0]);
    return { node: version, nodeMajor, meetsMinimum: nodeMajor >= 20 };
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
