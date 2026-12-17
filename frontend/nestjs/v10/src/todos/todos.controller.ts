/**
 * NestJS controller for the signed-in user's todos, exposing list, create,
 * update, delete and clear-completed endpoints.
 *
 * @author Animesh Kumar Dubey
 */
import { Body, Controller, Delete, Get, HttpCode, HttpStatus, Param, ParseIntPipe, Patch, Post, Query } from '@nestjs/common';
import { CurrentUser } from '../auth/current-user.decorator';
import { User } from '../logic/auth';
import { Todo } from '../logic/todos';
import { ClearTodosQueryDto, CreateTodoDto, TodoListQueryDto, UpdateTodoDto } from './dto/todo.dto';
import { TodoList, TodosService } from './todos.service';

/**
 * `/api/todos`. No `@Public()`, so the global JwtAuthGuard requires a token
 * and `@CurrentUser()` is always set.
 */
@Controller('todos')
export class TodosController {
  constructor(private readonly todos: TodosService) {}

  /** `GET /api/todos?filter=all|active|completed` */
  @Get()
  list(@CurrentUser() user: User, @Query() query: TodoListQueryDto): Promise<TodoList> {
    return this.todos.list(user.email, query.filter);
  }

  /** `POST /api/todos` answers 201 Created (Nest's default for POST). */
  @Post()
  create(@CurrentUser() user: User, @Body() body: CreateTodoDto): Promise<Todo> {
    return this.todos.create(user.email, body.title);
  }

  /** `PATCH /api/todos/:id` */
  @Patch(':id')
  update(
    @CurrentUser() user: User,
    @Param('id', ParseIntPipe) id: number,
    @Body() body: UpdateTodoDto,
  ): Promise<Todo> {
    return this.todos.update(user.email, id, body);
  }

  /** `DELETE /api/todos?completed=true` removes every completed todo. */
  @Delete()
  clearCompleted(@CurrentUser() user: User, @Query() _query: ClearTodosQueryDto): Promise<{ removed: number }> {
    return this.todos.clearCompleted(user.email);
  }

  /** `DELETE /api/todos/:id` answers 204 No Content. */
  @Delete(':id')
  @HttpCode(HttpStatus.NO_CONTENT)
  remove(@CurrentUser() user: User, @Param('id', ParseIntPipe) id: number): Promise<void> {
    return this.todos.remove(user.email, id);
  }
}
