/**
 * Names shared by the browser-free parts of auth. This file must stay free of
 * Node.js imports: the middleware imports it and runs in the Edge runtime,
 * where Node's modules (`node:crypto`, `fs` and friends) do not exist.
 *
 * @author Animesh Kumar Dubey
 */

/** Name of the httpOnly cookie that carries the signed session token. */
export const SESSION_COOKIE = 'tutorial_session';

/** A session lasts eight hours; the cookie and the token expire together. */
export const SESSION_MAX_AGE_SECONDS = 8 * 60 * 60;

/** Where signed-out visitors are sent. */
export const LOGIN_PATH = '/login';

/** Where a successful sign-in lands. */
export const AFTER_LOGIN_PATH = '/dashboard';
