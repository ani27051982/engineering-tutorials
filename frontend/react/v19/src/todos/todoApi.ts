/**
 * A fake "save" endpoint for new todos, so the page has something slow to
 * be optimistic about. A real app would POST the title and get back the
 * stored todo. The list itself still lives in memory (a reload starts empty).
 *
 * @author Animesh Kumar Dubey
 */

/** What the todo page needs from the server. */
export interface TodoApi {
  /** Resolves once the server has accepted the (already validated) title. */
  save(title: string): Promise<void>;
}

/** Builds a fake API that answers after `delayMs`. */
export function createTodoApi(delayMs = 200): TodoApi {
  return {
    save: () => new Promise((resolve) => setTimeout(resolve, delayMs)),
  };
}

/** The instance the app uses. */
export const todoApi: TodoApi = createTodoApi();
