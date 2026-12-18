#!/usr/bin/env bash
# One file to set up and run the MCP lessons (Python), including lesson 06's agent.
# Author: Animesh Kumar Dubey
#
#   ./setup-and-run.sh              set up both environments, run lesson 06's demo and its tests
#   ./setup-and-run.sh --all-tests  same, then run every test in this folder
#   ./setup-and-run.sh --setup-only only build the two environments
#
# Safe to run again: it reuses .venv and .venv-agent and only installs what is missing.
#
# Why two environments: lesson 06's agent uses langchain-mcp-adapters, which needs mcp 1.x,
# while the server and lessons 01-05 use mcp 2.x.
#   .venv        mcp 2.x   the server, lessons 01-05, the demo launcher and all the tests
#   .venv-agent  mcp 1.x   the agent; started for you, you never activate it
#
# Needs Python 3.12 or newer. Pick one with PYTHON=/path/to/python3.12 ./setup-and-run.sh
# (on a Mac: brew install python@3.12).

set -euo pipefail

cd "$(dirname "$0")"

MODE="lesson-06"
case "${1:-}" in
  "") ;;
  --all-tests) MODE="all" ;;
  --setup-only) MODE="setup" ;;
  -h|--help) sed -n '2,18p' "$0" | sed 's/^# \{0,1\}//'; exit 0 ;;
  *) echo "Unknown option: $1 (try --help)" >&2; exit 2 ;;
esac

step() { printf '\n==> %s\n' "$*"; }

# 1. Find Python 3.12 or newer
find_python() {
  if [ -n "${PYTHON:-}" ]; then echo "$PYTHON"; return; fi
  for candidate in python3.14 python3.13 python3.12 python3; do
    if command -v "$candidate" >/dev/null 2>&1 &&
       "$candidate" -c 'import sys; sys.exit(0 if sys.version_info >= (3, 12) else 1)' 2>/dev/null; then
      echo "$candidate"; return
    fi
  done
  echo ""
}

BASE_PYTHON="$(find_python)"
if [ -z "$BASE_PYTHON" ] ||
   ! "$BASE_PYTHON" -c 'import sys; sys.exit(0 if sys.version_info >= (3, 12) else 1)' 2>/dev/null; then
  echo "Python 3.12 or newer is needed and was not found." >&2
  echo "On a Mac: brew install python@3.12, then run this script again." >&2
  echo "Or point at one: PYTHON=/path/to/python3.12 ./setup-and-run.sh" >&2
  exit 1
fi
step "Using $("$BASE_PYTHON" --version) ($(command -v "$BASE_PYTHON" || echo "$BASE_PYTHON"))"

# 2. Main environment (mcp 2.x)
if [ ! -x .venv/bin/python ]; then
  step "Creating the main environment in .venv"
  "$BASE_PYTHON" -m venv .venv
else
  step "Reusing the main environment in .venv"
fi
step "Installing requirements.txt into .venv"
.venv/bin/python -m pip install --quiet --upgrade pip
.venv/bin/python -m pip install --quiet -r requirements.txt

# 3. Agent environment (mcp 1.x + langchain-mcp-adapters)
if [ ! -x .venv-agent/bin/python ]; then
  step "Creating the agent environment in .venv-agent"
  "$BASE_PYTHON" -m venv .venv-agent
else
  step "Reusing the agent environment in .venv-agent"
fi
step "Installing requirements-agent.txt into .venv-agent"
.venv-agent/bin/python -m pip install --quiet --upgrade pip
.venv-agent/bin/python -m pip install --quiet -r requirements-agent.txt

export AGENT_PYTHON="${AGENT_PYTHON:-$PWD/.venv-agent/bin/python}"
PY=.venv/bin/python

if [ "$MODE" = "setup" ]; then
  step "Setup done. Run ./setup-and-run.sh to see the demo and tests."
  exit 0
fi

# 4. Lesson 06 demo: the agent starts the MCP server and calls its tools
step "Running lesson 06's agent demo"
LESSON_PATH="$(ls -d [0-9][0-9]-*/ | sed 's#/$##' | paste -sd: -)"
PYTHONPATH="$LESSON_PATH" "$PY" -m mcp_agent.main

# 5. Tests
if [ "$MODE" = "all" ]; then
  step "Running every test in this folder"
  "$PY" -m pytest -q
else
  step "Running lesson 06's tests"
  "$PY" -m pytest -q tests -k "06"
fi

step "All done. Next time you can just run ./setup-and-run.sh again."
