/**
 * NestJS service for per-user todo CRUD that scopes every query to the owner
 * and applies the shared todo rules.
 *
 * @author Animesh Kumar Dubey
 */
import { Injectable, NotFoundException } from '@nestjs/common';
import { InjectRepository } from '@nestjs/typeorm';
import { Repository } from 'typeorm';
import { isPossibleId } from '../common/integer-id';
import { asBadRequest } from '../common/logic-errors';
import { Todo, TodoFilter, TodoState, remainingCount, remainingLabel, validateTitle, visibleTodos } from '../logic/todos';
import { TodoEntity, toTodo } from './todo.entity';

/** Response of `GET /api/todos`. */
export interface TodoList {
  todos: Todo[];
  remaining: number;
  label: string;
}

/** Fields a PATCH may change. */
export interface TodoChanges {
  title?: string;
  done?: boolean;
}

/**
 * Per-user todos in the database.
 *
 * Every query includes `owner`, so one user can never read or change
 * another's todo; asking for someone else's id is a plain 404, the same as an
 * id that does not exist (a 403 would confirm that the id exists).
 */
@Injectable()
export class TodosService {
  constructor(@InjectRepository(TodoEntity) private readonly todos: Repository<TodoEntity>) {}

  /** The owner's todos through the shared filter and counters. */
  async list(owner: string, filter = 'all'): Promise<TodoList> {
    const rows = await this.todos.find({ where: { owner }, order: { id: 'ASC' } });
    // The shared functions take a TodoState; nextId is unused for reading.
    const state: TodoState = { todos: rows.map(toTodo), nextId: 0 };
    return {
      todos: asBadRequest(() => visibleTodos(state, filter as TodoFilter)),
      remaining: remainingCount(state),
      label: remainingLabel(state),
    };
  }

  /** Validates the title with the shared rules, then inserts. */
  async create(owner: string, title: string | undefined): Promise<Todo> {
    const clean = asBadRequest(() => validateTitle(title ?? ''));
    const saved = await this.todos.save(this.todos.create({ owner, title: clean, done: false }));
    return toTodo(saved);
  }

  /**
   * Renames and/or ticks one of the owner's todos.
   *
   * One UPDATE with the owner in its WHERE, then a read of the result. Reading
   * the row first and calling `save()` looks the same, but `save()` inserts an
   * entity it does not find: a todo deleted in between would come back.
   */
  async update(owner: string, id: number, changes: TodoChanges): Promise<Todo> {
    const { title, done } = changes;
    const columns: TodoChanges = {};
    if (title !== undefined) columns.title = asBadRequest(() => validateTitle(title));
    if (done !== undefined) columns.done = done;
    // An UPDATE without columns is a syntax error, so an empty PATCH only reads.
    if (isPossibleId(id) && Object.keys(columns).length > 0) await this.todos.update({ id, owner }, columns);
    return toTodo(await this.findOwned(owner, id));
  }

  /** Deletes one of the owner's todos. */
  async remove(owner: string, id: number): Promise<void> {
    const result = isPossibleId(id) ? await this.todos.delete({ id, owner }) : null;
    if (!result?.affected) throw notFound(id);
  }

  /** Deletes the owner's completed todos and says how many went. */
  async clearCompleted(owner: string): Promise<{ removed: number }> {
    const result = await this.todos.delete({ owner, done: true });
    return { removed: result.affected ?? 0 };
  }

  private async findOwned(owner: string, id: number): Promise<TodoEntity> {
    const todo = isPossibleId(id) ? await this.todos.findOneBy({ id, owner }) : null;
    if (!todo) throw notFound(id);
    return todo;
  }
}

/** Same wording as the shared logic's error for an unknown id. */
function notFound(id: number): NotFoundException {
  return new NotFoundException(`No todo with id ${id}`);
}
