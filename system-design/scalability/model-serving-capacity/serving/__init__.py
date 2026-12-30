"""Serving a large language model: limits in tokens, a running batch, a router that knows the prompts, spare servers.

The servers are simulated, everything around them is real code. Read it in the order in which a request passes:

* :mod:`serving.doors`, :mod:`serving.keys`: HTTP requests in, streams out; logins and signed calls;
* :mod:`serving.gateway`, :mod:`serving.limits`, :mod:`serving.usage`: how much a customer may ask for, and what it cost;
* :mod:`serving.router`, :mod:`serving.line`, :mod:`serving.breaker`: which server, who is next, and what if one dies;
* :mod:`serving.engine`, :mod:`serving.memory`, :mod:`serving.prompts`: one model server, step by step;
* :mod:`serving.fleet`, :mod:`serving.autoscaler`: servers that need minutes to start, and when to order them;
* :mod:`serving.formulas`: the same on paper;
* :mod:`serving.loop`: the clock below all of it, moved by a simulation, by a test, or by the real time;
* :mod:`serving.system` puts these together in one process, :mod:`serving.live` on real ports with :mod:`serving.admin` and
  :mod:`serving.metrics`; :mod:`serving.sim` holds the experiments, :mod:`serving.settings` every number.

:mod:`serving.sample` is the shortest program that uses it.

Author: Animesh Kumar Dubey
"""
