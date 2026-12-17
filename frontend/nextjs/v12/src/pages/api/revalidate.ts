/**
 * API route that triggers on-demand ISR by calling res.revalidate on the
 * what's-new ISR page.
 *
 * @author Animesh Kumar Dubey
 */
import type { NextApiRequest, NextApiResponse } from 'next';
import { ISR_PATH } from '@/whats-new/features';

/**
 * POST /api/revalidate: on-demand ISR (`res.revalidate`, stable in 12.2).
 * A real endpoint must check a secret token (for example from your CMS
 * webhook) before revalidating; this demo only rebuilds one harmless page.
 */
export default async function revalidateHandler(req: NextApiRequest, res: NextApiResponse) {
  if (req.method !== 'POST') {
    res.setHeader('Allow', 'POST');
    return res.status(405).json({ error: 'Method not allowed' });
  }
  try {
    await res.revalidate(ISR_PATH);
    return res.status(200).json({ revalidated: true });
  } catch {
    return res.status(500).json({ revalidated: false });
  }
}
