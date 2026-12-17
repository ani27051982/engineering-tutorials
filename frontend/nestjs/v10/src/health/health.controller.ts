import { Controller, Get } from '@nestjs/common';
import { Public } from '../auth/public.decorator';

/** `GET /api/health`: a liveness probe for load balancers and the curl check. */
@Public()
@Controller('health')
export class HealthController {
  /** Always `{ status: 'ok' }` while the process can serve requests. */
  @Get()
  check(): { status: 'ok' } {
    return { status: 'ok' };
  }
}
