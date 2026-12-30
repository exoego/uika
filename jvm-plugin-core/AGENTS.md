# Notes for Agents: JVM build-tool integrations

Rules every integration shares. Each tool's own notes live in its directory's
`AGENTS.md`, which imports this file. The reasons behind the shared code are in the
Javadoc of `UikaCli`, `DumpFormat`, `ClasspathDump` and `JfrEvidence`.

## Shared sources

- Use no `record` and no other syntax that Scala 2.12's Java parser does not know. sbt
  compiles these sources through it. `UikaCli.JdkSource` describes the misleading error.
- Every build that compiles these sources sets javac release 17 explicitly and guards the
  class-file version of its own output. The guard must fail on an empty read.
  `ClassFileFloorTest` has the reasons.
- `core.clj` ports `UikaCli` and the dump writer by hand for the two Clojure front ends.
  Make the same change there.

## Every integration

- The CLI version defaults to the plugin's own version, so one bump updates both. Never
  hardcode a CLI version.
- A project that compiles nothing is not a module. As a module it becomes a check run
  without application roots, and `--fail-on reachable` then fails on breaks the real
  modules proved unreachable. Each tool needs its own test for this.
- A knob has the name of its CLI flag, spelled the way the tool spells names. The `uika`
  prefix appears only where the whole build shares one namespace, such as Gradle project
  properties, sbt keys and system properties. To rename a knob, rename the CLI flag.
- `--json` and `--verdicts-json` stay CLI-only on purpose. `--json` writes to stdout, and
  every integration mixes that stream with stderr and its own log lines.
  `--verdicts-json` is an evaluation stream for `tools/jvm-probe`. `--markdown` writes to
  a file, so it is the one a plugin could forward. None does yet.
- Collection uses JFR and not `-Xlog` on purpose. A recording has the load stack of every
  class from JDK 17 on, and each process gets its own file. The default limits are safe.
  250MB is far above the class-load volume, and a stack depth of 64 cuts only the outer
  frames.

## Doc pages

`DocPageContractTest` checks the section order and the knobs of every tool page. Nothing
checks the option table and the "a few tools only" list in `docs/build-tools.md`. Update
both by hand when a knob is added or renamed.
