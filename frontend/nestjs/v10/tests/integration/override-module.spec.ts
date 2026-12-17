/**
 * Integration tests for override-module.
 *
 * @author Animesh Kumar Dubey
 */
import { INestApplication, Module } from '@nestjs/common';
import { CLOCK, ClockModule } from '../../src/whats-new/clock.module';
import { WhatsNewService } from '../../src/whats-new/whats-new.service';
import { createApp } from '../support/app';

/** A stand-in for ClockModule that always says the same time. */
@Module({
  providers: [{ provide: CLOCK, useValue: () => new Date('2023-06-14T00:00:00.000Z') }],
  exports: [CLOCK],
})
class FrozenClockModule {}

/**
 * What's new in Nest 10: `overrideModule(...).useModule(...)` replaces a
 * whole imported module in the testing module, here deep inside AppModule.
 */
describe('overrideModule (new in Nest 10)', () => {
  let app: INestApplication;

  beforeAll(async () => {
    app = await createApp((builder) => builder.overrideModule(ClockModule).useModule(FrozenClockModule));
  });
  afterAll(() => app.close());

  it('the WhatsNewService now reads the frozen clock', () => {
    expect(app.get(WhatsNewService).readClock().computedAt).toBe('2023-06-14T00:00:00.000Z');
  });
});
