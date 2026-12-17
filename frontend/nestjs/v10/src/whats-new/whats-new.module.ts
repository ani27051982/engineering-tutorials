/**
 * NestJS module for the what's new in NestJS 10 lesson, importing the clock
 * module.
 *
 * @author Animesh Kumar Dubey
 */
import { Module } from '@nestjs/common';
import { ClockModule } from './clock.module';
import { WhatsNewController } from './whats-new.controller';
import { WhatsNewService } from './whats-new.service';

/** The "what's new in Nest 10" lesson. */
@Module({
  imports: [ClockModule],
  controllers: [WhatsNewController],
  providers: [WhatsNewService],
})
export class WhatsNewModule {}
