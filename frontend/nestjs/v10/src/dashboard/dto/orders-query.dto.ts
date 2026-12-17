/**
 * Query DTO for the orders list endpoint with an optional status string.
 *
 * @author Animesh Kumar Dubey
 */
import { IsOptional, IsString } from 'class-validator';

/** Query of `GET /api/orders`; DashboardService checks the status value. */
export class OrdersQueryDto {
  @IsOptional()
  @IsString()
  status?: string;
}
