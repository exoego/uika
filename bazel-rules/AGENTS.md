# Notes for Agents: bazel-rules/

The shared plugin rules are in `jvm-plugin-core/AGENTS.md`. Claude Code imports it below.

@../jvm-plugin-core/AGENTS.md

## Bazel Rules Notes

Comments at the point of use and `bazel-rules/it/` hold the invariants. Only what neither
can hold lives here.

- No test reaches the CLI download, because `UIKA_CLI_PATH` replaces it in the integration
  tests. After touching `private/cli_repository.bzl`, fetch a published version by hand. An
  unpinned fetch prints the pin, a correct pin is silent and a wrong pin fails.
- No test reaches the version override in `extensions.bzl` either. The checksum it drops
  is empty at a git revision and exists only in a released archive.
- The `uika` macro needs no guard against duplicate targets. Bazel rejects a repeated
  label itself.
