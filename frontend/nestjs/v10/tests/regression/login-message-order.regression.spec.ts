/**
 * Regression tests for login-message-order.regression.
 *
 * @author Animesh Kumar Dubey
 */
import { ValidationPipe, BadRequestException } from '@nestjs/common';
import { LoginDto } from '../../src/auth/dto/login.dto';

/**
 * Bug guarded: login errors came back in a different order (or with several
 * messages per field) than validateLogin gives, so a frontend that shows
 * `message[0]` under the email field showed the password error there.
 * The pipe must report email first and one message per field.
 */
describe('regression: login validation messages, email first, one per field', () => {
  const pipe = new ValidationPipe({ whitelist: true, transform: true, stopAtFirstError: true });

  it('returns both failing messages in field order', async () => {
    const error = await pipe
      .transform({ password: 'short', email: 'not-an-email' }, { type: 'body', metatype: LoginDto })
      .catch((e: BadRequestException) => e);
    expect((error as BadRequestException).getResponse()).toEqual({
      statusCode: 400,
      error: 'Bad Request',
      message: ['Enter a valid email', 'Password must be at least 8 characters'],
    });
  });
});
