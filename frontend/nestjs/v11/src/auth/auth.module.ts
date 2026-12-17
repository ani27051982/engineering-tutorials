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
        secret: config.get<string>('JWT_SECRET', DEFAULT_JWT_SECRET),
        signOptions: { expiresIn: '1h' },
      }),
    }),
  ],
  controllers: [AuthController],
  providers: [AuthService, { provide: APP_GUARD, useClass: JwtAuthGuard }],
  exports: [AuthService],
})
export class AuthModule {}
