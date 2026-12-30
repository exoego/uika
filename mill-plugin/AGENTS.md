# Notes for Agents: mill-plugin/

The shared plugin rules are in `jvm-plugin-core/AGENTS.md`. Claude Code imports it below.

@../jvm-plugin-core/AGENTS.md

## Mill Plugin Notes

- Use `Task.ctx().workspace` for the default output path and for relative arguments, never
  `BuildCtx.workspaceRoot`. The latter does not follow `UnitTester`, so the tests still pass
  while the dump lands in the plugin's own tree.
- The check derives `--jdk-release` from declared releases only. A module that declares
  none and compiles on a lower `jvmVersion` can therefore be over-claimed. Reading
  `javaHome()` in the check would fix it, but could download that JDK on the machine that
  runs the check.
- Custom `//|` header keys cannot carry settings. Mill rejects or silently ignores them.
- No mise backend installs the Mill launcher, so the `mill` script is committed.
