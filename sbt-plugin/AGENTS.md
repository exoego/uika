# Notes for Agents: sbt-plugin/

The shared plugin rules are in `jvm-plugin-core/AGENTS.md`. Claude Code imports it below.

@../jvm-plugin-core/AGENTS.md

## sbt Plugin Notes

- Do not add an empty unit-test source set. Every line of `UikaPlugin.scala` sits in a `:=`
  body and needs real sbt values, so the scripted builds are the tests.
