# Todos (Angular 15)

**Concept.** A component that owns no business rules: it renders state from a
store service and forwards user actions to it. The rules (trim, 100-character
limit, ids never reused) are the pure functions in `core/logic/todos.ts`.

## Files

| File | Role |
|---|---|
| `todos.component.ts` | Standalone page: typed reactive form, list, filters, `OnPush` + `async` pipe |
| `todo-store.service.ts` | `TodoStore` (`providedIn: 'root'`): two `BehaviorSubject`s combined into one `view$` |

`app.routes.ts` loads the component directly:
`loadComponent: () => import('./todos/todos.component').then((m) => m.TodosComponent)`.

## The Angular 15 idiom

- **Standalone component, no module.** `imports` lists what the template
  uses, so you can read the dependencies off the component itself.
- Typed, non-nullable `FormControl<string>`; `inject()` instead of a constructor.

```ts
@Component({
  selector: 'app-todos',
  standalone: true,
  imports: [ReactiveFormsModule, NgIf, NgFor, AsyncPipe],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `…`,
})
export class TodosComponent {
  private readonly store = inject(TodoStore);
  readonly form = new FormGroup({ title: new FormControl('', { nonNullable: true }) });
}
```

## Common mistakes

- Forgetting an import: `*ngFor` cannot work unless `NgFor` (or
  `CommonModule`) is in the component's `imports`; read the compiler's
  diagnostics rather than assuming the list rendered.
- Mutating the state array instead of returning a new state: `OnPush` never notices.
- `form.value.title` is `string | undefined`; use `getRawValue()`.
- `[aria-pressed]="x"` does not compile; ARIA needs `[attr.aria-pressed]="x"`.
