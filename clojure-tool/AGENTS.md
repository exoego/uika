# Notes for Agents: clojure-tool/

The shared plugin rules are in `jvm-plugin-core/AGENTS.md`. Claude Code imports it below.

@../jvm-plugin-core/AGENTS.md

## Clojure Tool Notes

- `core.clj` downloads the CLI jar itself because both front ends share it and it stays
  free of either resolver. The CLI is a plain jar now, so moving the fetch into each front
  end is open work and not a rejected design.
