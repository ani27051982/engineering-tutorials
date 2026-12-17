/**
 * TypeORM entity for the per-user todo table, plus a mapper that strips the
 * owner field from responses.
 *
 * @author Animesh Kumar Dubey
 */
import { Column, Entity, Index, PrimaryGeneratedColumn } from 'typeorm';
import { Todo } from '../logic/todos';

/**
 * The `todo` table: one row per todo, every user's todos in one table.
 *
 * `@PrimaryGeneratedColumn()` on SQLite is `INTEGER PRIMARY KEY AUTOINCREMENT`,
 * which never hands out an id twice, the same promise the shared `addTodo`
 * makes with `nextId`.
 */
@Entity('todo')
export class TodoEntity {
  @PrimaryGeneratedColumn()
  id: number;

  /** Email of the user who owns the todo (the JWT `sub`). */
  @Index()
  @Column('varchar')
  owner: string;

  @Column('varchar', { length: 100 })
  title: string;

  @Column('boolean', { default: false })
  done: boolean;
}

/** The public shape: never leak `owner` to the client. */
export function toTodo(entity: TodoEntity): Todo {
  return { id: entity.id, title: entity.title, done: entity.done };
}
