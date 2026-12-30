# Notes for Agents: gradle-plugin/

The shared plugin rules are in `jvm-plugin-core/AGENTS.md`. Claude Code imports it below.

@../jvm-plugin-core/AGENTS.md

## Gradle Plugin Notes

- The root `uika {}` extension and its `-Puika*` twins are the only way to configure the
  plugin. Do not add a public task setting or a per-module override. The maintainer chose
  one way to configure over a per-module `configurationName`.
