import { Module } from '@nestjs/common';
import { ClockModule } from './clock.module';
import { WhatsNewController } from './whats-new.controller';
import { WhatsNewService } from './whats-new.service';

/** The "what's new in Nest 11" lesson. */
@Module({
  imports: [ClockModule],
  controllers: [WhatsNewController],
  providers: [WhatsNewService],
})
export class WhatsNewModule {}
