import { FollowsLoginRules } from './login-rule.validator';

/**
 * Body of `POST /api/auth/login`.
 *
 * The global ValidationPipe validates it before the controller runs; a
 * failure becomes `400` with `message` = the failing messages, email first
 * (class-validator reports properties in declaration order).
 */
export class LoginDto {
  @FollowsLoginRules('email')
  email: string;

  @FollowsLoginRules('password')
  password: string;
}
