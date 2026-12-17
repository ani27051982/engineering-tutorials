/**
 * NestJS controller for the auth endpoints: a public login route that returns a
 * JWT and a protected who-am-I route.
 *
 * @author Animesh Kumar Dubey
 */
import { Body, Controller, Get, HttpCode, HttpStatus, Post } from '@nestjs/common';
import { User } from '../logic/auth';
import { AuthService, LoginResult } from './auth.service';
import { CurrentUser } from './current-user.decorator';
import { LoginDto } from './dto/login.dto';
import { Public } from './public.decorator';

/** `/api/auth/*`: sign in and "who am I". */
@Controller('auth')
export class AuthController {
  constructor(private readonly auth: AuthService) {}

  /**
   * `POST /api/auth/login`. Public, of course. `@HttpCode(200)` because a
   * login creates no resource, and Nest's default for POST is 201.
   */
  @Public()
  @Post('login')
  @HttpCode(HttpStatus.OK)
  login(@Body() body: LoginDto): Promise<LoginResult> {
    return this.auth.login(body.email, body.password);
  }

  /** `GET /api/auth/me`: not public, so the global guard has already checked the token. */
  @Get('me')
  me(@CurrentUser() user: User): User {
    return user;
  }
}
