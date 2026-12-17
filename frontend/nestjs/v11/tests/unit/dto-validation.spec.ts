/**
 * Unit tests for dto-validation.
 *
 * @author Animesh Kumar Dubey
 */
import { plainToInstance } from 'class-transformer';
import { validate } from 'class-validator';
import { LoginDto } from '../../src/auth/dto/login.dto';
import { validateLogin } from '../../src/logic/auth';
import { ClearTodosQueryDto, CreateTodoDto, UpdateTodoDto } from '../../src/todos/dto/todo.dto';

/** The messages the ValidationPipe would put in `message`, in order. */
async function messages(cls: new () => object, body: object): Promise<string[]> {
  const errors = await validate(plainToInstance(cls, body), { whitelist: true, stopAtFirstError: true });
  return errors.flatMap((e) => Object.values(e.constraints ?? {}));
}

describe('LoginDto (unit)', () => {
  const cases: [string, object][] = [
    ['empty body', {}],
    ['blank email', { email: '   ', password: 'Passw0rd!' }],
    ['bad email', { email: 'demo@example', password: 'Passw0rd!' }],
    ['short password', { email: 'demo@example.com', password: 'short' }],
    ['spaces are characters', { email: 'demo@example.com', password: '        ' }],
    ['valid', { email: ' demo@example.com ', password: 'Passw0rd!' }],
  ];

  it.each(cases)('agrees with the shared validateLogin: %s', async (_name, body) => {
    const expected = Object.values(validateLogin({ email: '', password: '', ...(body as any) })).filter(Boolean);
    expect(await messages(LoginDto, body)).toEqual(expected);
  });

  it('treats non-string fields as empty instead of crashing', async () => {
    expect(await messages(LoginDto, { email: 42, password: ['x'] })).toEqual(['Email is required', 'Password is required']);
  });
});

describe('todo DTOs (unit)', () => {
  it('leaves a missing title to validateTitle, but rejects a non-string one', async () => {
    expect(await messages(CreateTodoDto, {})).toEqual([]);
    expect(await messages(CreateTodoDto, { title: 7 })).toEqual(['title must be a string']);
  });

  it('accepts a partial update and checks the types', async () => {
    expect(await messages(UpdateTodoDto, { done: true })).toEqual([]);
    expect(await messages(UpdateTodoDto, { done: 'yes' })).toEqual(['done must be a boolean value']);
  });

  it('requires completed=true to clear', async () => {
    expect(await messages(ClearTodosQueryDto, { completed: 'true' })).toEqual([]);
    expect(await messages(ClearTodosQueryDto, {})).toEqual(['Pass completed=true to remove the completed todos']);
  });
});
