# Handbook corpus

Author: Animesh Kumar Dubey

Eight short pages from a fictional engineering and support handbook (caching, data retention,
deployments, incidents, on-call, production access, rate limits, refunds). Lessons 05 to 08
load, split, index, search and evaluate them. Each page has a `# Title` and three `## Section`
headings, which lesson 05 turns into 24 chunks with ids such as `refunds#1`.

The content is invented for the lessons. Changing a page changes retrieval results, so expect
golden files under `tests/regression/golden/` to need a reviewed update (`make golden`).
