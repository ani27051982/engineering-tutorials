import { IsOptional, IsString } from 'class-validator';

/** Query of `GET /api/orders`; DashboardService checks the status value. */
export class OrdersQueryDto {
  @IsOptional()
  @IsString()
  status?: string;
}
