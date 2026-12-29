/**
 * NestJS auth module registering JwtModule with the secret from ConfigService
 * and installing JwtAuthGuard as the global guard.
 *
 * @author Animesh Kumar Dubey
 */
import { Module } from '@nestjs/common';
import { ConfigService } from '@nestjs/config';
import { APP_GUARD } from '@nestjs/core';
import { JwtModule } from '@nestjs/jwt';
import { AuthController } from './auth.controller';
import { AuthService } from './auth.service';
import { JwtAuthGuard } from './jwt-auth.guard';

/** Default secret for local runs only; set JWT_SECRET anywhere real. */
export const DEFAULT_JWT_SECRET = 'dev-only-secret';

/**
 * The key that signs the tokens: JWT_SECRET, or the default on a developer's
 * machine. Whoever knows the key can sign a token for any user, and the default
 * is public, so with NODE_ENV=production the app refuses to start on it.
 */
export function jwtSecret(config: ConfigService): string {
  const secret = config.get<string>('JWT_SECRET') || DEFAULT_JWT_SECRET;
  if (secret === DEFAULT_JWT_SECRET && config.get<string>('NODE_ENV') === 'production') {
    throw new Error('Set JWT_SECRET: the default secret is public and must not sign tokens in production');
  }
  return secret;
}

/**
 * The auth lesson.
 *
 * - `JwtModule.registerAsync` reads the secret through ConfigService, so it
 *   comes from the environment (or .env) at startup, not from the code.
 * - `APP_GUARD` makes JwtAuthGuard global: it runs before every controller
 *   and resolver in the app, not just the ones in this module.
 */
@Module({
  imports: [
    JwtModule.registerAsync({
      inject: [ConfigService],
      useFactory: (config: ConfigService) => ({
        secret: jwtSecret(config),
        signOptions: { expiresIn: '1h' },
      }),
    }),
  ],
  controllers: [AuthController],
  providers: [AuthService, { provide: APP_GUARD, useClass: JwtAuthGuard }],
  exports: [AuthService],
})
export class AuthModule {}
