/**
 * Public NestJS controller demonstrating NestJS 11 features: Express 5 named
 * wildcards, JSON logging, the Node runtime check and a cached clock.
 *
 * @author Animesh Kumar Dubey
 */
import { CacheInterceptor, CacheKey, CacheTTL } from '@nestjs/cache-manager';
import { Controller, Get, Param, Query, UseInterceptors } from '@nestjs/common';
import { Public } from '../auth/public.decorator';
import { WhatsNewService } from './whats-new.service';

/** TTL of the cached clock demo, in milliseconds. */
export const CLOCK_TTL_MS = 2_000;

/** `/api/whats-new/*`: public demos of the Nest 11 features. */
@Public()
@Controller('whats-new')
export class WhatsNewController {
  constructor(private readonly whatsNew: WhatsNewService) {}

  /** `GET /api/whats-new`: the feature list. */
  @Get()
  features() {
    return this.whatsNew.features();
  }

  /**
   * `GET /api/whats-new/docs/<anything>/<nested>`.
   *
   * Express 5 (path-to-regexp 8) needs the wildcard to have a name. On
   * Express 4 (Nest 10) this route was written `docs/*`; path-to-regexp 8
   * rejects that pattern, and Nest 11 only rescues it with a warning and an
   * automatic conversion. Note that `*path` needs at least one segment:
   * `/docs` alone is a 404, and `docs{/*path}` would make it optional.
   */
  @Get('docs/*path')
  docs(@Param('path') segments: string[]) {
    return this.whatsNew.docsPage(segments);
  }

  /** `GET /api/whats-new/json-log?message=hi`: what Nest 11's JSON logger prints. */
  @Get('json-log')
  jsonLog(@Query('message') message = 'Hello from NestJS 11') {
    return this.whatsNew.jsonLog(message);
  }

  /** `GET /api/whats-new/runtime`: Node.js version check. */
  @Get('runtime')
  runtime() {
    return this.whatsNew.runtime();
  }

  /**
   * `GET /api/whats-new/cached-clock`: call it twice within two seconds and
   * `reads` stays the same; the second answer came from the Keyv store.
   */
  @Get('cached-clock')
  @UseInterceptors(CacheInterceptor)
  @CacheKey('cached-clock') // one entry, whatever the query string (see DashboardController)
  @CacheTTL(CLOCK_TTL_MS)
  cachedClock() {
    return this.whatsNew.readClock();
  }
}
