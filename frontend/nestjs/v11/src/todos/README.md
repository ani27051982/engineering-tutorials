# Todos: per-user CRUD with TypeORM

**Concept.** A REST resource that belongs to the signed-in user. Every query
includes the owner, so another user's todo is simply *not found* (404), not
*forbidden* (403, which would confirm it exists).

| File | Role |
|---|---|
| `todo.entity.ts` | `@Entity('todo')` with `owner`, plus `toTodo()` so `owner` never leaks to the client |
| `dto/todo.dto.ts` | body and query DTOs (`CreateTodoDto`, `UpdateTodoDto`, `TodoListQueryDto`, `ClearTodosQueryDto`) |
| `todos.service.ts` | `list`, `create`, `update`, `remove`, `clearCompleted`, using the shared `validateTitle`, `visibleTodos`, `remainingLabel` |
| `todos.controller.ts` | `GET/POST /api/todos`, `PATCH/DELETE /api/todos/:id`, `DELETE /api/todos?completed=true` |

## The idioms used here

- `@CurrentUser()` (from the auth lesson) gives the owner; no token, no call.
- `@HttpCode(HttpStatus.NO_CONTENT)` for `DELETE /:id` (204); `POST` keeps
  Nest's default 201.
- Two kinds of validation, on purpose: the DTO checks *types*
  (`@IsString()`, `@IsBoolean()`), the shared `validateTitle` checks the
  *rules*, and `asBadRequest` turns its `Error` into a 400 whose message is
  exactly what the todo screens show:

```ts
async create(owner: string, title: string | undefined): Promise<Todo> {
  const clean = asBadRequest(() => validateTitle(title ?? '')); // "Title is required"
  const saved = await this.todos.save(this.todos.create({ owner, title: clean, done: false }));
  return toTodo(saved);
}
```

- `@PrimaryGeneratedColumn()` is `AUTOINCREMENT` on SQLite, so a deleted id
  is never handed out again (see the regression test). On the real databases
  it is a sequence (PostgreSQL), `AUTO_INCREMENT` (MySQL), an identity column
  (Oracle, SQL Server), with the same promise (`make test-db` checks it).
- `done` is `@Column({ type: Boolean })`, which each database stores its own
  way (`boolean`, `tinyint`, `NUMBER`, `bit`) and TypeORM turns back into
  `true` / `false`; `createdAt` is a `@CreateDateColumn` the database fills.

- `update` is one `UPDATE ... WHERE id = ? AND owner = ?`, then a read:

```ts
if (Object.keys(columns).length > 0) await this.todos.update({ id, owner }, columns);
return toTodo(await this.findOwned(owner, id)); // 404 when it is gone
```

  Reading the entity, changing it and calling `save()` is the more common form,
  and it has a hole: `save()` inserts an entity it does not find, so a todo
  that another request deletes in between comes back.

## In NestJS 11

Unchanged from the NestJS 10 folder. One Express 5 detail worth knowing:
`res.status()` now rejects invalid codes and `req.body` is `undefined`
(not `{}`) when no body parser ran; Nest's own body parsing hides both here.

## Common mistakes

- `findOneBy({ id })` without the owner: any signed-in user could edit any todo.
- `@IsOptional()` on a PATCH field: it skips the checks for `null` too, so
  `{"done": null}` reaches the NOT NULL column (500). `UpdateTodoDto` uses
  `@ValidateIf((dto) => dto.done !== undefined)`.
- Returning the entity itself: the client sees `owner` and every future column.
- `ValidationPipe({ whitelist: true })` strips undecorated fields, so every
  DTO property needs at least one class-validator decorator.
- Trusting the database to tell `Ana@x.com` from `ana@x.com`: MySQL and
  SQL Server compare text case-insensitively by default.
- Caching this route by URL (see the dashboard lesson): user B would get
  user A's list.
