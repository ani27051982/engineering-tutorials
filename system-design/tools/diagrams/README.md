# Diagram modules

One module per case study added after the first six. Each module:

```python
from render_diagrams import Canvas, box, zone, chip, legend, golden  # and any other helper

PATTERN = "consistent-hashing"          # the folder under system-design/


def architecture() -> Canvas: ...
def algorithms() -> Canvas: ...


DIAGRAMS = {"architecture": architecture, "algorithms": algorithms}
```

`python3 system-design/tools/render_diagrams.py --only <pattern>` renders just that
folder, and `--check` validates every layout without writing files.
