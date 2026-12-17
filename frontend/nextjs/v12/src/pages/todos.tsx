/**
 * Todos page that renders the client-side todo app under a heading.
 *
 * @author Animesh Kumar Dubey
 */
import Head from 'next/head';
import { TodoApp } from '@/todos/TodoApp';

/** /todos. Pure client state, so this page is static HTML plus JavaScript. */
export default function TodosPage() {
  return (
    <>
      <Head>
        <title>Todos</title>
      </Head>
      <h1>Todos</h1>
      <TodoApp />
    </>
  );
}
