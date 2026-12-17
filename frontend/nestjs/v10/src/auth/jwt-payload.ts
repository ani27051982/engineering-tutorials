import { Request } from 'express';
import { User } from '../logic/auth';

/** What we put inside the token. `sub` (subject) is the standard claim for "who". */
export interface JwtPayload {
  sub: string;
  name: string;
}

/** An Express request after JwtAuthGuard has verified the token. */
export interface AuthenticatedRequest extends Request {
  user?: User;
}
