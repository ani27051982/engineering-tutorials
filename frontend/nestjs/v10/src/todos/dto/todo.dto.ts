/**
 * DTOs for the todo endpoints: create and update bodies, the list filter query
 * and the clear-completed query.
 *
 * @author Animesh Kumar Dubey
 */
import { IsBoolean, IsIn, IsOptional, IsString, ValidateIf } from 'class-validator';

/**
 * Body of `POST /api/todos`.
 *
 * Only the *type* is checked here. Whether the title is blank or too long is
 * the shared `validateTitle`'s call (see TodosService), so the 400 message is
 * exactly what the todo screens show: "Title is required".
 * `ValidateIf` lets a missing title through to that check instead of
 * failing with class-validator's own "title must be a string".
 */
export class CreateTodoDto {
  @ValidateIf((dto: CreateTodoDto) => dto.title !== undefined && dto.title !== null)
  @IsString()
  title?: string;
}

/**
 * Body of `PATCH /api/todos/:id`: rename, tick, or both.
 *
 * `ValidateIf`, not `@IsOptional()`: that one skips the checks for `null` as
 * well as for a missing field, and `{"done": null}` would reach the database.
 */
export class UpdateTodoDto {
  @ValidateIf((dto: UpdateTodoDto) => dto.title !== undefined)
  @IsString()
  title?: string;

  @ValidateIf((dto: UpdateTodoDto) => dto.done !== undefined)
  @IsBoolean()
  done?: boolean;
}

/** Query of `GET /api/todos`; the filter itself is checked by `visibleTodos`. */
export class TodoListQueryDto {
  @IsOptional()
  @IsString()
  filter?: string;
}

/** Query of `DELETE /api/todos?completed=true`. */
export class ClearTodosQueryDto {
  @IsIn(['true'], { message: 'Pass completed=true to remove the completed todos' })
  completed: string;
}
