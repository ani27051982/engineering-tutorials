/**
 * NestJS service that checks credentials against the demo accounts with the
 * shared logic and signs a JWT on success.
 *
 * @author Animesh Kumar Dubey
 */
import { Injectable, UnauthorizedException } from '@nestjs/common';
import { JwtService } from '@nestjs/jwt';
import { Account, DEMO_ACCOUNTS, User, authenticate } from '../logic/auth';
import { JwtPayload } from './jwt-payload';

/** What a successful sign-in returns. */
export interface LoginResult {
  accessToken: string;
  user: User;
}

/**
 * Checks credentials with the shared `authenticate` and issues JWTs.
 *
 * The demo accounts are the same ones the frontend lessons accept
 * (demo@example.com / Passw0rd!). A real app keeps users in a table with
 * hashed passwords (bcrypt/argon2), never plain text.
 */
@Injectable()
export class AuthService {
  private readonly accounts: Account[] = DEMO_ACCOUNTS;

  constructor(private readonly jwt: JwtService) {}

  /** @throws UnauthorizedException("Invalid email or password") */
  async login(email: string, password: string): Promise<LoginResult> {
    const user = authenticate(this.accounts, email, password);
    // One message for both "no such user" and "wrong password", so the API
    // does not reveal which emails have accounts.
    if (!user) throw new UnauthorizedException('Invalid email or password');
    const payload: JwtPayload = { sub: user.email, name: user.name };
    return { accessToken: await this.jwt.signAsync(payload), user };
  }
}
