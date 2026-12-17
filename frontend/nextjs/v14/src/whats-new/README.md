# What's new in Next.js 14

Next.js 14.0 shipped in October 2023; 14.1 (January 2024) and 14.2 (April
2024) followed. There were no new routing concepts: 14 made the App Router's
data mutation story stable. The page `/whats-new` explains each feature and
runs a demo inside a `data-testid="whatsnew-demo"` box.

| Feature | Release | Demo |
|---|---|---|
| Server Actions (stable) + `revalidatePath` | 14.0 | `LikeForm.tsx` posts to `addLike` (`actions.ts`), which bumps a server counter and revalidates the prerendered `/whats-new` |
| `useFormState` / `useFormStatus` | 14.0 (React canary bundled by Next.js) | `ShoutForm.tsx` + `shout`; `src/auth/SubmitButton.tsx` |
| `viewport` export | 14.0 | `ViewportDemo.tsx` reads the theme colour exported by the root layout |
| Partial Prerendering | 14.0 developer preview | Mentioned only (canary) |
| Turbopack for `next dev` | progressing, RC by 14.2 | Mentioned only |

```ts
'use server';
export async function addLike(): Promise<void> {
  incrementLikes();
  revalidatePath('/whats-new'); // the response re-renders the page with the new count
}
```

The like counter lives in server memory: fine for one `next start` process,
not for production.

## Common mistakes

- Forgetting `revalidatePath`/`revalidateTag` after a mutation: the cached
  page keeps showing the old data.
- Expecting `useFormState` in `react` itself: in Next.js 14 it comes from
  `react-dom` (React 19 renames it `useActionState` and moves it to `react`).
- Putting `themeColor` in `metadata`: it moved to `viewport` in 14.
