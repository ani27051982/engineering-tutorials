/**
 * Custom class-validator decorator that applies the shared login validation
 * rules and messages to the login DTO fields.
 *
 * @author Animesh Kumar Dubey
 */
import { ValidationArguments, ValidationOptions, registerDecorator } from 'class-validator';
import { LoginErrors, validateLogin } from '../../logic/auth';

/** Non-strings (a number, a missing field) count as empty, like a blank form field. */
const text = (value: unknown): string => (typeof value === 'string' ? value : '');

function errorFor(dto: object, field: keyof LoginErrors): string | null {
  const body = dto as Record<string, unknown>;
  return validateLogin({ email: text(body.email), password: text(body.password) })[field];
}

/**
 * A custom class-validator decorator that delegates to the shared
 * `validateLogin`, so the API rejects exactly what the sign-in forms reject,
 * with the same messages, and the rules live in one place.
 *
 * Built-ins such as `@IsEmail()` would use a *different* email pattern and
 * different messages, and the frontends and the API would drift apart.
 */
export function FollowsLoginRules(field: keyof LoginErrors, options?: ValidationOptions): PropertyDecorator {
  return (target: object, propertyName: string | symbol) => {
    registerDecorator({
      name: 'followsLoginRules',
      target: target.constructor,
      propertyName: propertyName as string,
      options,
      validator: {
        validate: (_value: unknown, args: ValidationArguments) => errorFor(args.object, field) === null,
        defaultMessage: (args?: ValidationArguments) => (args ? errorFor(args.object, field) ?? '' : ''),
      },
    });
  };
}
