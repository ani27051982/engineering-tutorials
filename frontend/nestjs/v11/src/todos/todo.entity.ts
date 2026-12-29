/**
 * TypeORM entity for the per-user todo table, plus a mapper that strips the
 * owner field from responses. The boolean and timestamp columns map portably
 * to SQLite, PostgreSQL, MySQL, Oracle and SQL Server.
 *
 * @author Animesh Kumar Dubey
 */
import { Column, CreateDateColumn, Entity, Index, PrimaryGeneratedColumn } from 'typeorm';
import { Todo } from '../logic/todos';

/**
 * The `todo` table: one row per todo, every user's todos in one table.
 *
 * `@PrimaryGeneratedColumn()` never hands out an id twice, the same promise
 * the shared `addTodo` makes with `nextId`: `INTEGER PRIMARY KEY AUTOINCREMENT`
 * on SQLite, SERIAL on PostgreSQL, AUTO_INCREMENT on MySQL (the counter
 * survives restarts since 8.0), an identity column on Oracle and IDENTITY(1,1)
 * on SQL Server.
 */
@Entity('todo')
export class TodoEntity {
  @PrimaryGeneratedColumn()
  id: number;

  /**
   * Email of the user who owns the todo (the JWT `sub`). 255 fits the longest
   * valid address (254). Beware: MySQL and SQL Server compare text
   * case-insensitively by default, PostgreSQL, Oracle and SQLite do not.
   */
  @Index()
  @Column({ type: String, length: 255 })
  owner: string;

  /**
   * `validateTitle` allows 100 characters; the column has room for 300 because
   * Oracle counts a VARCHAR2 length in *bytes*, and one character (one unit of
   * a JavaScript string's `length`) takes up to three bytes in UTF-8. With
   * `length: 100` a valid title of 100 Hindi letters failed there (ORA-12899).
   */
  @Column({ type: String, length: 300 })
  title: string;

  /**
   * `type: Boolean` (the JS constructor, not the string 'boolean') lets each
   * driver pick its own column and convert back to true/false: BOOLEAN on
   * PostgreSQL, TINYINT on MySQL, NUMBER on Oracle (TypeORM does not use 23ai's
   * new BOOLEAN), BIT on SQL Server, BOOLEAN on SQLite. SQL Server and Oracle
   * reject the string 'boolean'.
   */
  @Column({ type: Boolean, default: false })
  done: boolean;

  /**
   * Set by the database on insert. TypeORM picks TIMESTAMP DEFAULT now() on
   * PostgreSQL, DATETIME(6) DEFAULT CURRENT_TIMESTAMP(6) on MySQL, TIMESTAMP
   * DEFAULT CURRENT_TIMESTAMP on Oracle, DATETIME2 DEFAULT getdate() on SQL
   * Server and DATETIME DEFAULT datetime('now') on SQLite. None of these keeps
   * a time zone, so the value is the server's local time: keep servers on UTC
   * (the containers are). Optional in TypeScript because the database, not
   * our code, fills it. Not part of the API response.
   */
  @CreateDateColumn()
  createdAt?: Date;
}

/** The public shape: never leak `owner` to the client. */
export function toTodo(entity: TodoEntity): Todo {
  return { id: entity.id, title: entity.title, done: entity.done };
}
