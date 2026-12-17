/**
 * Todos route page that sets the title metadata and renders the client-side
 * todo app under a heading.
 *
 * @author Animesh Kumar Dubey
 */
import type { Metadata } from 'next';
import { TodoApp } from '@/todos/TodoApp';

export const metadata: Metadata = { title: 'Todos' };

/** /todos: a Server Component page around one Client Component. */
export default function TodosPage() {
  return (
    <>
      <h1>Todos</h1>
      <TodoApp />
    </>
  );
}
