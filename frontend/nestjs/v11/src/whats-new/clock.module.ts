import { Module } from '@nestjs/common';

/** Injection token for "what time is it", so tests can freeze time. */
export const CLOCK = Symbol('CLOCK');

/** A function that returns the current time. */
export type Clock = () => Date;

/**
 * Provides the real clock. The tests replace this whole module with
 * `Test.createTestingModule(...).overrideModule(ClockModule).useModule(...)`,
 * the module-level override `@nestjs/testing` has had since Nest 10.
 */
@Module({
  providers: [{ provide: CLOCK, useValue: (() => new Date()) as Clock }],
  exports: [CLOCK],
})
export class ClockModule {}
