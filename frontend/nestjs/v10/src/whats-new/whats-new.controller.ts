/**
 * Public NestJS controller demonstrating NestJS 10 features: the feature list,
 * SWC build check, Node runtime check and a cached clock.
 *
 * @author Animesh Kumar Dubey
 */
import { CacheInterceptor, CacheTTL } from '@nestjs/cache-manager';
import { Controller, Get, UseInterceptors } from '@nestjs/common';
import { Public } from '../auth/public.decorator';
import { WhatsNewService } from './whats-new.service';

/** TTL of the cached clock demo, in milliseconds (cache-manager 5). */
export const CLOCK_TTL_MS = 2_000;

/** `/api/whats-new/*`: public demos of the Nest 10 features. */
@Public()
@Controller('whats-new')
export class WhatsNewController {
  constructor(private readonly whatsNew: WhatsNewService) {}

  /** `GET /api/whats-new`: the feature list. */
  @Get()
  features() {
    return this.whatsNew.features();
  }

  /** `GET /api/whats-new/build`: "swc" after `make build`. */
  @Get('build')
  build() {
    return this.whatsNew.builder();
  }

  /** `GET /api/whats-new/runtime`: Node.js version check. */
  @Get('runtime')
  runtime() {
    return this.whatsNew.runtime();
  }

  /**
   * `GET /api/whats-new/cached-clock`: call it twice within two seconds and
   * `reads` stays the same, because CacheInterceptor answered the second call.
   */
  @Get('cached-clock')
  @UseInterceptors(CacheInterceptor)
  @CacheTTL(CLOCK_TTL_MS)
  cachedClock() {
    return this.whatsNew.readClock();
  }
}
