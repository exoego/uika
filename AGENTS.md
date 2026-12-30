# Notes for Agents

README.md is the source of truth for purpose, workflows and the high-level
design. Detail pages live under `docs/`. CONTRIBUTING.md covers building,
testing, the goldens and the probe. PUBLISHING.md covers releases.

Most invariants live in comments at their point of use or are locked by tests.
This file holds only what none of these can. Do not repeat them here.

## Changing the CLI

- Regression-test parser and ordering changes by diffing `uika dump <jar>`
  output before and after. Dump order follows physical entry offsets, so sort
  both sides first if the change can affect read order.
- A new golden scenario needs a row in `cli-java/tests/scenarios.tsv`, a named
  test in `GoldenTest` and a blessed golden file. `make probe` answer-checks the
  same rows, so keep out a fixture whose verdict is `class became interface`,
  `interface became class`, `class became abstract` or `super method became
  abstract`. The JVM rejects all four, but `MethodHandles.Lookup` links them, and
  the probe would fail the run with a false positive. Cover such a fixture in
  `IntegrationTest`.
- The JDK index of `--jdk-release` is the last layer of both resolution scopes.
  This inverts real boot delegation on purpose. With the JDK first, a checked
  javax pair (a jaxb-api upgrade under `--jdk-release 8`) would resolve from the
  JDK's bundled copy and mask the pair's own changes. Do not reorder.
- The same JDK index sits in both scopes, so its gaps cancel out. The one
  exception is the version-lag `extends final class` check, which reads a single
  side. It judges a JDK superclass as of the given release, which may not match
  the runtime actually deployed (`java/awt/PointerInfo` became final in 19).

## Where the rest lives

Read the relevant one before working in that area. Claude Code loads a
directory's `AGENTS.md` by itself when working there. In any other harness, read
the path.

- `cli-java/AGENTS.md` has the accepted gaps in the checks, the rejected designs, and
  the memory and speed rules.
- `jvm-plugin-core/AGENTS.md` has the invariants every build-tool integration
  shares. Each integration directory has its own `AGENTS.md` that imports it.
- `.claude/skills/uika-performance/SKILL.md` has the benchmark workloads, expected
  numbers, tuning knobs and rejected approaches. Read it before benchmarking,
  profiling or touching the hot path.

There is no `CLAUDE.md` on purpose. Claude Code 2.1.277+ reads `AGENTS.md` only
while no `CLAUDE.md` or `CLAUDE.local.md` exists in or above the working
directory. Adding either one, even an uncommitted local one, silently hides
every `AGENTS.md` in the repository.

Module layout is not documented on purpose, because a hand-kept table drifts.
