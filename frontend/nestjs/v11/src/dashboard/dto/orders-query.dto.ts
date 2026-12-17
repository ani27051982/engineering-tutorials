/**
 * Query DTO for the orders list status filter; the date filter is parsed
 * separately by the controller.
 *
 * @author Animesh Kumar Dubey
 */
import { IsOptional, IsString } from 'class-validator';

/**
 * Query of `GET /api/orders`; DashboardService checks the status value.
 * `from` is not declared here: the controller reads it with its own
 * `ParseDatePipe`, and `whitelist` only strips it from this object.
 */
export class OrdersQueryDto {
  @IsOptional()
  @IsString()
  status?: string;
}
