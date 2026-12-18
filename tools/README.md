# Fixture generator

[![coverage](https://img.shields.io/endpoint?url=https://raw.githubusercontent.com/ani27051982/engineering-tutorials/badges/fixtures--tools.json)](https://github.com/ani27051982/engineering-tutorials/actions/workflows/fixtures.yml)

Author: Animesh Kumar Dubey

`generate_fixtures.py` is the single source of the shared regression fixtures in
`dsa/fixtures/regression` and `designpatterns/fixtures/regression`, which the regression
suites of every language read. It runs small reference implementations (here and in
`reference/`) over hand-picked inputs and writes their results as JSON. The docstring at the
top of the script explains how to add a case.

```bash
python3 tools/generate_fixtures.py          # rewrite the fixtures (review the diff)
cd tools && python3 -m pytest               # the generator's own tests
```

The tests in `tests/` check that the generator reproduces every committed fixture byte for
byte, that its reference implementations follow the shared encoding rules, and that an
extension module in `reference/` cannot silently rewrite an existing fixture. CI
(`.github/workflows/fixtures.yml`) runs them with line coverage, fails below 90%, and also
regenerates the fixtures and fails if anything changed.
