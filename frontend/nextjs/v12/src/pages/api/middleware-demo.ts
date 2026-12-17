import type { NextApiRequest, NextApiResponse } from 'next';

/** GET /api/middleware-demo. The x-handled-by header is added by middleware, not here. */
export default function middlewareDemoHandler(_req: NextApiRequest, res: NextApiResponse) {
  res.status(200).json({ message: 'Hello from an API route' });
}
