# Notes for Agents: cli-java/

The pure-Java CLI. Invariants live in the Javadoc at their point of use and in the tests.
README "How it works" describes the two passes. This file holds only the accepted gaps,
the rejected designs and the rules that span files.

Stdout, the JSON, the verdicts stream and the exit codes are pinned by the goldens, the
probe and the integration tests. Argue for a change in any of them as a detection change.

## Accepted gaps in the linkage checks

- Shadowed copies (`Check.shadowedNewClasses`, `Check.shadowedOldClasses`).
  - Upgraded jars are never treated as shadowing each other.
  - The invocation probe is built before pass 1 from the new index without the copies.
  - A copy that loaded before the upgrade but loses after it is compared as the old
    version, not as itself.
  - Positions match by path. If the before dump spells a jar differently, the old index
    stays as it is and the copy's breaks are reported. The Bazel PR gate does this, since
    it puts the baseline jars under `/tmp/uika-baseline`.
  - The same path is taken to hold the same bytes in both builds. A classesDir, a sibling
    project's output or a SNAPSHOT jar rebuilt by the same change counts as unchanged.
- Nestmate access does not validate NestMembers. This can only lose a violation.
- Sealing does not model the same-module condition. This can only lose a violation. There
  is no version-lag variant, because a sealed type and its permitted subclasses compile
  together and ship in one artifact.
- `Check.compilerGeneratedOnly` hides a method that is a bridge on both sides and final in
  new. Only kotlinc emits a final bridge.
- A `super` call from a class whose direct superclass is also a consumer class is missed
  when the caller names no library class.

## References whose owner is outside the library

`Check.changedMembers` lists the members and pass 1 keeps references to them by name and
descriptor. Two wider designs were measured and rejected.

- Comparing all access flags cost 15% of wall time and 40MB. JDK 17 dropped `native` from
  `Object.hashCode`, so a JDK 11 to 17 run kept every `hashCode()` call.
- Reading the body of every class that calls a method named like a changed one cost 18%.
  A caller that names no library class is judged from its pool alone, so a static flip is
  not seen there.

Two misses wait for a real witness. Both leave `Sub.m()` silent.

- A library class stops extending the supertype whose member it inherited.
- A class leaves the library.

## SPI provider breaks

- A provider line that the new service file drops is not reported. It is a library
  decision and not provably a break.
- No golden can cover this check, because `Check.check` has no jar paths to read
  `META-INF/services` from. Cover it in `CheckTest`, and in `IntegrationTest` through
  `Commands.runCheck`.

## Reachability and evidence

- Reachability edges cost 10% to 33% more RSS, so keep them gated on the app roots.
- Losing invocation evidence is the weak direction. No evidence means latent, and latent
  passes `--fail-on reachable`. Argue this point for any change that swallows an error
  there.
- Run the tests on JDK 22 or newer after touching the `class+load+cause` parsing. The
  pinned toolchain is older and skips that half of
  `IntegrationTest.aRealJvmEmittedClassLoadLogPromotesTheViolation`.

## Suggestions

- `Pom` is a string scan on purpose. Before changing it, compare the old and new
  implementation over every POM in the local caches.
- Advice depends on the POM cache of the checking machine, so identical dumps can print
  different advice on a runner that holds only jars. Carrying the optional flag in the
  dump was rejected. It needs a format change in every plugin, and nothing improves until
  both sides are dumped again.

## Memory and speed rules

- Put data proportional to the scan in off-heap arenas (`IntArena`, `Intern`). Allocate
  nothing per class on the scan path (`Scratch`, `IntPool`).
- Do not keep `Scratch` state across a fork or join. A worker that waits may run another
  path's task on the same thread.
- Workers may read the class graph during the scan only through `ClassGraph.contains`. Any
  other read needs the same release and acquire pairing.
- Read bytes with plain arithmetic in a method that runs long before C2 gets to it
  (`ClassParser.be16`). Keep the `VarHandle` loops in `Intern.hash` and
  `ModifiedUtf8.isAscii`, which reach C2 within milliseconds.
- FFM is final only in JDK 22, so the Java 17 floor rules it out.
