package net.exoego.uika.gradle;

import net.exoego.uika.plugin.core.StubCli;
import net.exoego.uika.plugin.core.UikaCli;
import org.gradle.testkit.runner.BuildTask;
import org.gradle.testkit.runner.GradleRunner;
import org.gradle.testkit.runner.TaskOutcome;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Exercises uikaUpgradeCheck against a fake Maven repository containing stub uika-cli jars
 * ({@link StubCli}).
 */
final class UpgradeCheckTaskIntegrationTest {
    private static final String CLEAN_VERSION = "9.9.9";
    private static final String VIOLATION_VERSION = "9.9.8";
    /// A CLI that could not run at all. Exit 2 is a different failure from exit 1, and the
    /// task has to say so: a bad flag or an unreadable dump is not a finding to act on.
    private static final String CLI_ERROR_VERSION = "9.9.7";

    @TempDir
    Path projectDir;

    @TempDir
    Path repoDir;

    private Path before;
    private Path after;

    @BeforeEach
    void setUp() throws Exception {
        // The printed lines must reach the build output through the task's logger
        // (inherited stdio dies with the daemon).
        publishStubCli(CLEAN_VERSION, "uika-stub: dependency changes: 0", 0);
        publishStubCli(VIOLATION_VERSION, "VIOLATION in stub.jar", 1);
        publishStubCli(CLI_ERROR_VERSION, "error: cannot open before.json", 2);

        write(projectDir.resolve("settings.gradle.kts"), """
                rootProject.name = "dummy-uika-consumer"
                """);
        write(projectDir.resolve("build.gradle.kts"), """
                plugins {
                    id("net.exoego.uika")
                }

                repositories {
                    maven {
                        url = uri("%s")
                        metadataSources { artifact() }
                    }
                }
                """.formatted(repoDir.toUri()));
        before = Files.writeString(projectDir.resolve("before.json"), "{}");
        after = Files.writeString(projectDir.resolve("after.json"), "{}");
    }

    @Test
    void resolvesAndRunsCli() throws Exception {
        var result = runner(CLEAN_VERSION).build();

        var task = result.task(":uikaUpgradeCheck");
        assertNotNull(task, "task did not run");
        assertEquals(TaskOutcome.SUCCESS, task.getOutcome());
        assertTrue(Files.exists(Path.of(before + ".marker")),
                "stub binary was not executed with --before " + before);
        assertTrue(result.getOutput().contains("uika-stub: dependency changes: 0"),
                () -> "CLI output did not reach the build log:\n" + result.getOutput());
        // Default policy is the strictest; the plugin passes it explicitly.
        String args = Files.readString(Path.of(before + ".args"));
        assertTrue(args.contains("--fail-on any"),
                () -> "expected default --fail-on any in CLI invocation: " + args);
        // The jar must be told it is the child, or it starts a second JVM for its flags
        // and the one Gradle started idles for the whole check.
        assertEquals("true", Files.readString(Path.of(before + ".child")).strip());
    }

    @Test
    void passesFailOnToCli() throws Exception {
        var result = runner(CLEAN_VERSION)
                .withArguments(
                        "uikaUpgradeCheck",
                        "--stacktrace",
                        "-PuikaBefore=" + before,
                        "-PuikaAfter=" + after,
                        "-PuikaCliVersion=" + CLEAN_VERSION,
                        "-PuikaFailOn=reachable")
                .build();

        assertEquals(TaskOutcome.SUCCESS, result.task(":uikaUpgradeCheck").getOutcome());
        String args = Files.readString(Path.of(before + ".args"));
        assertTrue(args.contains("--fail-on reachable"),
                () -> "-PuikaFailOn was not forwarded to the CLI: " + args);
    }

    @Test
    void failOnConfigurableFromBuildScript() throws Exception {
        // Declarative config in build.gradle.kts (the uika extension), no -PuikaFailOn.
        write(projectDir.resolve("build.gradle.kts"), """
                plugins {
                    id("net.exoego.uika")
                }

                repositories {
                    maven {
                        url = uri("%s")
                        metadataSources { artifact() }
                    }
                }

                uika {
                    failOn = "reachable"
                }
                """.formatted(repoDir.toUri()));

        var result = runner(CLEAN_VERSION).build();

        assertEquals(TaskOutcome.SUCCESS, result.task(":uikaUpgradeCheck").getOutcome());
        String args = Files.readString(Path.of(before + ".args"));
        assertTrue(args.contains("--fail-on reachable"),
                () -> "build-script failOn was not forwarded to the CLI: " + args);
    }

    /// Per-module checking scans once per module, so a large build may want the union
    /// instead. Off by default in every integration, because a break that only one module's
    /// resolution shows can hide behind another module's version of the same jar.
    @Test
    void passesMergedClasspathToCli() throws Exception {
        var args = new String[] {
            "uikaUpgradeCheck",
            "--stacktrace",
            "-PuikaBefore=" + before,
            "-PuikaAfter=" + after,
            "-PuikaCliVersion=" + CLEAN_VERSION,
        };
        runner(CLEAN_VERSION).withArguments(args).build();
        assertFalse(Files.readString(Path.of(before + ".args")).contains("--merged-classpath"),
                "per-module checking is the default; the flag must not be sent unasked");

        // Bare, the everyday spelling: Gradle gives a valueless -P the empty string, and a
        // flag-shaped property that then reads as false would be a silent no-op.
        var merged = new String[args.length + 1];
        System.arraycopy(args, 0, merged, 0, args.length);
        merged[args.length] = "-PuikaMergedClasspath";
        runner(CLEAN_VERSION).withArguments(merged).build();
        String sent = Files.readString(Path.of(before + ".args"));
        assertTrue(sent.contains("--merged-classpath"),
                () -> "-PuikaMergedClasspath was not forwarded to the CLI: " + sent);

        // ...and =false turns it back off, so a CI script can pass a computed value.
        merged[args.length] = "-PuikaMergedClasspath=false";
        runner(CLEAN_VERSION).withArguments(merged).build();
        String off = Files.readString(Path.of(before + ".args"));
        assertFalse(off.contains("--merged-classpath"),
                () -> "-PuikaMergedClasspath=false still sent the flag: " + off);
    }

    /// Comma-separated, because suppressing a second finding for one CI run must not need a
    /// build-script edit. Every other integration already takes more than one from the
    /// command line, and Maven and Bazel already delimit theirs with a comma.
    @Test
    void passesExcludeFileToCli() throws Exception {
        Path excludeFile = write(projectDir.resolve("uika-exclude.toml"), """
                [[exclude]]
                owner = "lib/C"
                reason = "test"
                """);
        Path second = write(projectDir.resolve("uika-exclude-2.toml"), """
                [[exclude]]
                owner = "lib/D"
                reason = "test"
                """);

        var result = runner(CLEAN_VERSION)
                .withArguments(
                        "uikaUpgradeCheck",
                        "--stacktrace",
                        "-PuikaBefore=" + before,
                        "-PuikaAfter=" + after,
                        "-PuikaCliVersion=" + CLEAN_VERSION,
                        // A space after the comma too: a CI script assembling the value by
                        // hand writes one, and an untrimmed entry becomes a path that is not
                        // there.
                        "-PuikaExcludeFile=" + excludeFile + ", " + second)
                .build();

        assertEquals(TaskOutcome.SUCCESS, result.task(":uikaUpgradeCheck").getOutcome());
        String args = Files.readString(Path.of(before + ".args"));
        assertTrue(args.contains("--exclude-file " + excludeFile),
                () -> "-PuikaExcludeFile was not forwarded to the CLI: " + args);
        assertTrue(args.contains("--exclude-file " + second),
                () -> "-PuikaExcludeFile dropped everything after the first comma: " + args);
    }

    /// Gradle sets a bare `-PuikaExcludeFile` to the empty string, which used to resolve to
    /// the project DIRECTORY and hand the CLI a directory where a TOML file belongs. The
    /// same blank-is-unset rule the other knobs follow, for the same reason: a CI `env:`
    /// interpolation of an unset input produces an empty string rather than nothing.
    @Test
    void aBlankExcludeFilePropertyAddsNothing() throws Exception {
        var result = runner(CLEAN_VERSION)
                .withArguments(
                        "uikaUpgradeCheck",
                        "--stacktrace",
                        "-PuikaBefore=" + before,
                        "-PuikaAfter=" + after,
                        "-PuikaCliVersion=" + CLEAN_VERSION,
                        "-PuikaExcludeFile=")
                .build();

        assertEquals(TaskOutcome.SUCCESS, result.task(":uikaUpgradeCheck").getOutcome());
        String args = Files.readString(Path.of(before + ".args"));
        assertFalse(args.contains("--exclude-file"),
                () -> "a blank -PuikaExcludeFile should add no flag: " + args);
    }

    @Test
    void excludeFilesConfigurableFromBuildScript() throws Exception {
        Path excludeFile = write(projectDir.resolve("uika-exclude.toml"), """
                [[exclude]]
                owner = "lib/C"
                reason = "test"
                """);
        // Declarative config in build.gradle.kts (the uika extension), no -PuikaExcludeFile.
        write(projectDir.resolve("build.gradle.kts"), """
                plugins {
                    id("net.exoego.uika")
                }

                repositories {
                    maven {
                        url = uri("%s")
                        metadataSources { artifact() }
                    }
                }

                uika {
                    excludeFiles.from("%s")
                }
                """.formatted(repoDir.toUri(), excludeFile.toString().replace("\\", "\\\\")));

        var result = runner(CLEAN_VERSION).build();

        assertEquals(TaskOutcome.SUCCESS, result.task(":uikaUpgradeCheck").getOutcome());
        String args = Files.readString(Path.of(before + ".args"));
        assertTrue(args.contains("--exclude-file " + excludeFile),
                () -> "build-script excludeFiles was not forwarded to the CLI: " + args);
    }

    @Test
    void passesClassLoadLogAndDraftFileToCli() throws Exception {
        Path logDir = Files.createDirectories(projectDir.resolve("load-logs"));
        var draft = projectDir.resolve("uika-draft.toml");
        var result = runner(CLEAN_VERSION)
                .withArguments(
                        "uikaUpgradeCheck",
                        "--stacktrace",
                        "-PuikaBefore=" + before,
                        "-PuikaAfter=" + after,
                        "-PuikaCliVersion=" + CLEAN_VERSION,
                        "-PuikaJfr=" + logDir,
                        "-PuikaDraftExcludeFile=" + draft)
                .build();

        assertEquals(TaskOutcome.SUCCESS, result.task(":uikaUpgradeCheck").getOutcome());
        String args = Files.readString(Path.of(before + ".args"));
        assertTrue(args.contains("--class-load-log " + logDir),
                () -> "-PuikaJfr was not forwarded to the CLI: " + args);
        assertTrue(args.contains("--draft-exclude-file " + draft),
                () -> "-PuikaDraftExcludeFile was not forwarded to the CLI: " + args);
    }

    /// -PuikaJfr points Test tasks and the check at one directory: every Test JVM
    /// gets the StartFlightRecording flag recording jdk.ClassLoad there (JFR generates
    /// pid-unique file names), and without the property test JVMs stay untouched.
    @Test
    void classLoadLogPropertyInjectsTestJvmArgs() throws Exception {
        var logDir = projectDir.resolve("load-logs");
        write(projectDir.resolve("build.gradle.kts"), """
                plugins {
                    java
                    id("net.exoego.uika")
                }

                repositories {
                    maven {
                        url = uri("%s")
                        metadataSources { artifact() }
                    }
                }

                tasks.register("printTestJvmArgs") {
                    val args = tasks.test.get().allJvmArgs
                    doLast { println("TEST_JVM_ARGS=" + args) }
                }
                """.formatted(repoDir.toUri()));

        var with = GradleRunner.create()
                .withProjectDir(projectDir.toFile())
                .withArguments("printTestJvmArgs", "-PuikaJfr=" + logDir)
                .withPluginClasspath()
                .forwardOutput()
                .build();
        // Composed by the same core helper the plugin calls.
        String expected = UikaCli.jfrClassLoadJvmArg(logDir);
        assertTrue(with.getOutput().contains(expected),
                () -> "expected " + expected + " in test JVM args:\n" + with.getOutput());

        var without = GradleRunner.create()
                .withProjectDir(projectDir.toFile())
                .withArguments("printTestJvmArgs")
                .withPluginClasspath()
                .forwardOutput()
                .build();
        assertTrue(!without.getOutput().contains("-XX:StartFlightRecording"),
                () -> "test JVM args must stay untouched without the property:\n"
                        + without.getOutput());
    }

    /// A .jfr value on the knob is converted before the CLI runs: the recording itself
    /// never reaches the CLI, the converted text (with the probe class and its
    /// stack) does. The recording is REAL, made in this test JVM; the probe is compiled
    /// at runtime (JfrTestRecordings explains why a member class cannot serve).
    @Test
    void convertsAJfrRecordingBeforeInvokingTheCli() throws Exception {
        var probe = "UikaJfrProbeGradle";
        var jfr = projectDir.resolve("rec.jfr");
        net.exoego.uika.plugin.core.JfrTestRecordings.recordFreshClassLoad(
                projectDir, jfr, probe);

        var result = runner(CLEAN_VERSION)
                .withArguments(
                        "uikaUpgradeCheck",
                        "--stacktrace",
                        "-PuikaBefore=" + before,
                        "-PuikaAfter=" + after,
                        "-PuikaCliVersion=" + CLEAN_VERSION,
                        "-PuikaJfr=" + jfr)
                .build();

        assertEquals(TaskOutcome.SUCCESS, result.task(":uikaUpgradeCheck").getOutcome());
        // The injection skip must be said out loud: a collect run against a .jfr value
        // records nothing, and without this line the empty artifact has no symptom.
        assertTrue(result.getOutput().contains("consumption-only"),
                () -> "expected the consumption-only notice in the build output:\n"
                        + result.getOutput());
        String args = Files.readString(Path.of(before + ".args"));
        assertTrue(!args.contains("rec.jfr"),
                () -> "the raw recording must not reach the CLI: " + args);
        String converted = null;
        var words = args.trim().split(" ");
        for (var i = 0; i + 1 < words.length; i++) {
            if ("--class-load-log".equals(words[i])) {
                converted = words[i + 1];
            }
        }
        assertTrue(converted != null && converted.contains("jfr-class-load"),
                "expected a converted log under jfr-class-load in: " + args);
        String text = Files.readString(Path.of(converted));
        assertTrue(text.contains("Java stack when loading " + probe + ":"),
                () -> "converted log lost the probe load:\n" + text);
    }

    /// The bare -PuikaJfr default is a lazy provider: a build script relocating
    /// layout.buildDirectory AFTER the plugins block must land both halves — the injected
    /// test JVM flag and the check task's --class-load-log — under the final location,
    /// never under the pre-relocation default.
    @Test
    void bareClassLoadLogFollowsARelocatedBuildDirectory() throws Exception {
        write(projectDir.resolve("build.gradle.kts"), """
                plugins {
                    java
                    id("net.exoego.uika")
                }

                layout.buildDirectory = file("custom-build")

                repositories {
                    maven {
                        url = uri("%s")
                        metadataSources { artifact() }
                    }
                }

                tasks.register("printTestJvmArgs") {
                    val args = tasks.test.get().allJvmArgs
                    doLast { println("TEST_JVM_ARGS=" + args) }
                }
                """.formatted(repoDir.toUri()));

        var injected = GradleRunner.create()
                .withProjectDir(projectDir.toFile())
                .withArguments("printTestJvmArgs", "-PuikaJfr")
                .withPluginClasspath()
                .forwardOutput()
                .build();
        // toRealPath: Gradle canonicalizes the project directory (macOS /var vs
        // /private/var), and the bare default is derived from it.
        var relocated = projectDir.toRealPath()
                .resolve("custom-build").resolve("uika").resolve("jfr");
        String expected = UikaCli.jfrClassLoadJvmArg(relocated);
        assertTrue(injected.getOutput().contains(expected),
                () -> "expected " + expected + " in test JVM args:\n" + injected.getOutput());

        var checked = GradleRunner.create()
                .withProjectDir(projectDir.toFile())
                .withArguments(
                        "uikaUpgradeCheck",
                        "--stacktrace",
                        "-PuikaBefore=" + before,
                        "-PuikaAfter=" + after,
                        "-PuikaCliVersion=" + CLEAN_VERSION,
                        "-PuikaJfr")
                .withPluginClasspath()
                .forwardOutput()
                .build();
        assertEquals(TaskOutcome.SUCCESS, checked.task(":uikaUpgradeCheck").getOutcome());
        String args = Files.readString(Path.of(before + ".args"));
        assertTrue(args.contains("--class-load-log " + relocated),
                () -> "the check must read the relocated default: " + args);
    }

    @Test
    void jdkReleaseDefaultsToWhatTheBuildJvmServes() throws Exception {
        // No java plugin in the test project, so the default derivation falls to the JVM
        // running the build (the TestKit daemon uses this JVM), clamped to what its ct.sym
        // carries.
        runner(CLEAN_VERSION).build();

        var expected = UikaCli.ctSymCeiling(Runtime.version().feature());
        String args = Files.readString(Path.of(before + ".args"));
        assertTrue(args.contains("--jdk-release " + expected),
                () -> "expected derived --jdk-release " + expected + " in CLI invocation: " + args);
        // The CLI must read ct.sym from the build JVM, not whatever JAVA_HOME the
        // environment happens to export.
        // The release and UIKA_JDK are one decision, so the exported home has to be the JDK
        // the release was clamped against, not merely non-empty.
        var env = Files.readString(Path.of(before + ".env")).trim();
        assertEquals(System.getProperty("java.home"), env,
                "UIKA_JDK must be the JDK whose ct.sym the release was clamped against");
    }

    @Test
    void jdkReleaseDerivedFromTargetCompatibility() throws Exception {
        write(projectDir.resolve("build.gradle.kts"), """
                plugins {
                    java
                    id("net.exoego.uika")
                }

                java {
                    targetCompatibility = JavaVersion.VERSION_11
                }

                repositories {
                    maven {
                        url = uri("%s")
                        metadataSources { artifact() }
                    }
                }
                """.formatted(repoDir.toUri()));

        runner(CLEAN_VERSION).build();

        String args = Files.readString(Path.of(before + ".args"));
        assertTrue(args.contains("--jdk-release 11"),
                () -> "expected --jdk-release 11 from targetCompatibility: " + args);
    }

    @Test
    void jdkReleaseIsTheLowestAnySubprojectTargets() throws Exception {
        // A multi-module root usually applies no java plugin at all, which used to fall
        // straight through to the JVM running the build and report a release no module
        // compiles against. One flag serves the whole run, so the lowest target wins.
        // Each subproject declares its release in its OWN build script, and through a
        // different mechanism: `options.release` is what Gradle documents as pinning the API,
        // and the toolchain next to it is the COMPILER JDK, which must not be mistaken for
        // the release the bytecode runs on. Gradle refuses to configure a subproject whose
        // directory does not exist.
        Files.createDirectories(projectDir.resolve("older"));
        Files.createDirectories(projectDir.resolve("newer"));
        write(projectDir.resolve("settings.gradle.kts"), """
                rootProject.name = "root"
                include("older", "newer")
                """);
        write(projectDir.resolve("older/build.gradle.kts"), """
                plugins { java }
                java { toolchain { languageVersion = JavaLanguageVersion.of(%d) } }
                tasks.withType<JavaCompile>().configureEach { options.release = 11 }
                """.formatted(Runtime.version().feature()));
        write(projectDir.resolve("newer/build.gradle.kts"), """
                plugins { java }
                java { targetCompatibility = JavaVersion.VERSION_17 }
                """);
        write(projectDir.resolve("build.gradle.kts"), """
                plugins {
                    id("net.exoego.uika")
                }

                repositories {
                    maven {
                        url = uri("%s")
                        metadataSources { artifact() }
                    }
                }
                """.formatted(repoDir.toUri()));

        // With the configuration cache on, because deriving this reads other projects'
        // extensions and realizes their compileJava from a task input provider, and that is
        // exactly what a cache entry has to survive.
        runner(CLEAN_VERSION)
                .withArguments(
                        "uikaUpgradeCheck",
                        "--configuration-cache",
                        "--stacktrace",
                        "-PuikaBefore=" + before,
                        "-PuikaAfter=" + after,
                        "-PuikaCliVersion=" + CLEAN_VERSION)
                .build();

        String args = Files.readString(Path.of(before + ".args"));
        assertTrue(args.contains("--jdk-release 11"),
                () -> "expected the lowest subproject release (11), not 17, the toolchain, "
                        + "or the build JVM: " + args);
    }

    @Test
    void jdkReleasePropertyOverridesAndZeroDisables() throws Exception {
        runner(CLEAN_VERSION)
                .withArguments(
                        "uikaUpgradeCheck",
                        "--stacktrace",
                        "-PuikaBefore=" + before,
                        "-PuikaAfter=" + after,
                        "-PuikaCliVersion=" + CLEAN_VERSION,
                        "-PuikaJdkRelease=11")
                .build();
        String overridden = Files.readString(Path.of(before + ".args"));
        assertTrue(overridden.contains("--jdk-release 11"),
                () -> "-PuikaJdkRelease was not forwarded to the CLI: " + overridden);

        runner(CLEAN_VERSION)
                .withArguments(
                        "uikaUpgradeCheck",
                        "--stacktrace",
                        "-PuikaBefore=" + before,
                        "-PuikaAfter=" + after,
                        "-PuikaCliVersion=" + CLEAN_VERSION,
                        "-PuikaJdkRelease=0")
                .build();
        String disabled = Files.readString(Path.of(before + ".args"));
        assertTrue(!disabled.contains("--jdk-release"),
                () -> "-PuikaJdkRelease=0 must disable the JDK API layer: " + disabled);
    }

    /// A daemon pinned below the toolchain (gradle-daemon-jvm.properties, or a CI image on
    /// an older JDK) left the check reading the daemon's ct.sym, which stops at the daemon's
    /// release. A module compiling for a newer release was clamped down, and a JDK move to
    /// that release failed with exit 2 for want of its stubs. The check now reads the JDK
    /// such a module compiles with. Under the configuration cache, because the lookup is a
    /// mapped toolchain provider on the task and that is what an entry has to store.
    @Test
    void aToolchainNewerThanTheBuildJvmSuppliesCtSym() throws Exception {
        var newer = newerJdk();
        write(projectDir.resolve("build.gradle.kts"), """
                plugins {
                    java
                    id("net.exoego.uika")
                }

                java { toolchain { languageVersion = JavaLanguageVersion.of(%d) } }

                repositories {
                    maven {
                        url = uri("%s")
                        metadataSources { artifact() }
                    }
                }
                """.formatted(newer.feature(), repoDir.toUri()));

        String[] arguments = {
                "uikaUpgradeCheck",
                "--configuration-cache",
                "--stacktrace",
                "-PuikaBefore=" + before,
                "-PuikaAfter=" + after,
                "-PuikaCliVersion=" + CLEAN_VERSION,
                "-Porg.gradle.java.installations.paths=" + newer.home(),
                "-Porg.gradle.java.installations.auto-detect=false",
                "-Porg.gradle.java.installations.auto-download=false"};
        var result = runner(CLEAN_VERSION).withArguments(arguments).build();

        assertEquals(TaskOutcome.SUCCESS, result.task(":uikaUpgradeCheck").getOutcome());
        var env = Files.readString(Path.of(before + ".env")).trim();
        assertEquals(newer.feature(), UikaCli.installedRelease(Path.of(env)),
                () -> "UIKA_JDK must name the JDK " + newer.feature() + " toolchain, not " + env);
        assertNotEquals(System.getProperty("java.home"), env,
                "UIKA_JDK still names the build JVM");
        // The toolchain's ct.sym serves the module's release, so the flag names it. From JDK
        // 22 on that is the toolchain's own release and nothing is clamped. The expected value
        // is written out rather than taken from ctSymCeiling, so a ceiling that slipped back
        // to feature - 1 fails here and not only in the unit tests.
        String args = Files.readString(Path.of(before + ".args"));
        var release = java.util.regex.Pattern.compile("--jdk-release (\\d+)").matcher(args);
        assertTrue(release.find(), () -> "no --jdk-release in CLI invocation: " + args);
        var ownReleaseInCtSym = newer.feature() >= 22;
        var expected = ownReleaseInCtSym ? newer.feature() : newer.feature() - 1;
        assertEquals(expected, Integer.parseInt(release.group(1)),
                () -> "the release was clamped to the build JVM: " + args);
        if (ownReleaseInCtSym) {
            assertFalse(result.getOutput().contains("JDK API layer clamped to release"),
                    () -> "the toolchain's own release was announced as clamped:\n" + result.getOutput());
        }
        assertTrue(result.getOutput().contains(
                        "uika: reading ct.sym from the JDK " + newer.feature() + " at "),
                () -> "the switch to the toolchain was not announced:\n" + result.getOutput());

        // The stored entry carries the resolved record, so a reuse run must hand the CLI the
        // same JDK with no project left to look it up from.
        Files.delete(Path.of(before + ".env"));
        var reused = runner(CLEAN_VERSION).withArguments(arguments).build();
        assertEquals(TaskOutcome.SUCCESS, reused.task(":uikaUpgradeCheck").getOutcome());
        assertTrue(reused.getOutput().contains("Configuration cache entry reused"),
                () -> "the configuration cache entry was not reused:\n" + reused.getOutput());
        assertEquals(env, Files.readString(Path.of(before + ".env")).trim(),
                "UIKA_JDK changed on the cache-reuse run");
    }

    /// A JDK 21 ct.sym stops at 20, so a module on 21 is as far out of a 21 daemon's reach
    /// as one on 25. Gating the lookup on the daemon's own release left such a module
    /// clamped to 20 with its stubs one toolchain away. From JDK 22 on the daemon serves
    /// its own release and the toolchain is never asked.
    @Test
    void aModuleAtTheBuildJvmsReleaseNeedsItsToolchainOnlyBelowJdk22() throws Exception {
        var newer = newerJdk();
        var own = Runtime.version().feature();
        write(projectDir.resolve("build.gradle.kts"), """
                plugins {
                    java
                    id("net.exoego.uika")
                }

                java { toolchain { languageVersion = JavaLanguageVersion.of(%d) } }
                tasks.compileJava { options.release = %d }

                repositories {
                    maven {
                        url = uri("%s")
                        metadataSources { artifact() }
                    }
                }
                """.formatted(newer.feature(), own, repoDir.toUri()));

        var result = runner(CLEAN_VERSION)
                .withArguments(
                        "uikaUpgradeCheck",
                        "--stacktrace",
                        "-PuikaBefore=" + before,
                        "-PuikaAfter=" + after,
                        "-PuikaCliVersion=" + CLEAN_VERSION,
                        "-Porg.gradle.java.installations.paths=" + newer.home(),
                        "-Porg.gradle.java.installations.auto-detect=false",
                        "-Porg.gradle.java.installations.auto-download=false")
                .build();

        assertEquals(TaskOutcome.SUCCESS, result.task(":uikaUpgradeCheck").getOutcome());
        String args = Files.readString(Path.of(before + ".args"));
        assertTrue(args.contains("--jdk-release " + own),
                () -> "the module's own release " + own + " was clamped: " + args);
        var env = Files.readString(Path.of(before + ".env")).trim();
        var switched = result.getOutput().contains(
                "uika: reading ct.sym from the JDK " + newer.feature() + " at ");
        if (own < 22) {
            assertEquals(newer.feature(), UikaCli.installedRelease(Path.of(env)),
                    () -> "UIKA_JDK must name the JDK " + newer.feature() + " toolchain, not " + env);
            assertTrue(switched,
                    () -> "the switch to the toolchain was not announced:\n" + result.getOutput());
        } else {
            assertEquals(System.getProperty("java.home"), env,
                    "UIKA_JDK must stay the build JVM, whose ct.sym carries its own release");
            assertFalse(switched,
                    () -> "a toolchain the build JVM stands in for was announced:\n" + result.getOutput());
        }
    }

    /// With the layer off nothing reads ct.sym and no UIKA_JDK is exported, so the check
    /// must not resolve a toolchain it would never use. The same unresolvable toolchain as
    /// below, this time above the build JVM, so a lookup fails the build.
    @Test
    void aDisabledLayerResolvesNoToolchain() throws Exception {
        write(projectDir.resolve("build.gradle.kts"), """
                plugins {
                    java
                    id("net.exoego.uika")
                }

                java { toolchain { languageVersion = JavaLanguageVersion.of(%d) } }

                repositories {
                    maven {
                        url = uri("%s")
                        metadataSources { artifact() }
                    }
                }
                """.formatted(Runtime.version().feature() + 1, repoDir.toUri()));

        var result = runner(CLEAN_VERSION)
                .withArguments(
                        "uikaUpgradeCheck",
                        "--stacktrace",
                        "-PuikaBefore=" + before,
                        "-PuikaAfter=" + after,
                        "-PuikaCliVersion=" + CLEAN_VERSION,
                        "-PuikaJdkRelease=0",
                        "-Porg.gradle.java.installations.auto-detect=false",
                        "-Porg.gradle.java.installations.auto-download=false")
                .build();

        assertEquals(TaskOutcome.SUCCESS, result.task(":uikaUpgradeCheck").getOutcome());
        String args = Files.readString(Path.of(before + ".args"));
        assertFalse(args.contains("--jdk-release"),
                () -> "-PuikaJdkRelease=0 must disable the JDK API layer: " + args);
        assertFalse(result.getOutput().contains("uika: reading ct.sym from"),
                () -> "a JDK nothing reads was announced:\n" + result.getOutput());
    }

    /// A stated release is a statement about the whole build, so it reaches projects that
    /// compile nothing, such as the root of a multi-module build. One above the build JVM
    /// has no compileJava there to name a JDK, and the build JVM stays in charge.
    @Test
    void aStatedReleaseAboveTheBuildJvmNeedsCompileJavaToNameAJdk() throws Exception {
        var above = Runtime.version().feature() + 1;
        var result = runner(CLEAN_VERSION)
                .withArguments(
                        "uikaUpgradeCheck",
                        "--stacktrace",
                        "-PuikaBefore=" + before,
                        "-PuikaAfter=" + after,
                        "-PuikaCliVersion=" + CLEAN_VERSION,
                        "-PuikaJdkRelease=" + above)
                .build();

        assertEquals(TaskOutcome.SUCCESS, result.task(":uikaUpgradeCheck").getOutcome());
        assertEquals(System.getProperty("java.home"),
                Files.readString(Path.of(before + ".env")).trim(),
                "UIKA_JDK must stay the build JVM when no module names a JDK");
        // Clamped to what the build JVM serves, whatever its exact ceiling.
        String args = Files.readString(Path.of(before + ".args"));
        var release = java.util.regex.Pattern.compile("--jdk-release (\\d+)").matcher(args);
        assertTrue(release.find(), () -> "no --jdk-release in CLI invocation: " + args);
        assertTrue(Integer.parseInt(release.group(1)) <= Runtime.version().feature(),
                () -> "the stated " + above + " was not clamped to the build JVM: " + args);
        assertFalse(result.getOutput().contains("uika: reading ct.sym from"),
                () -> "the check named a JDK no module compiles with:\n" + result.getOutput());
    }

    /// Resolving a toolchain can provision a JDK, so the check must not touch one the build
    /// JVM can stand in for. With detection off and no installation registered, this
    /// toolchain cannot resolve at all, and the check still passes because it never asks.
    @Test
    void aToolchainTheBuildJvmCanStandInForIsNeverResolved() throws Exception {
        var older = Math.max(UikaCli.MIN_RELEASE, Runtime.version().feature() - 1);
        write(projectDir.resolve("build.gradle.kts"), """
                plugins {
                    java
                    id("net.exoego.uika")
                }

                java { toolchain { languageVersion = JavaLanguageVersion.of(%d) } }

                repositories {
                    maven {
                        url = uri("%s")
                        metadataSources { artifact() }
                    }
                }
                """.formatted(older, repoDir.toUri()));

        var result = runner(CLEAN_VERSION)
                .withArguments(
                        "uikaUpgradeCheck",
                        "--stacktrace",
                        "-PuikaBefore=" + before,
                        "-PuikaAfter=" + after,
                        "-PuikaCliVersion=" + CLEAN_VERSION,
                        "-Porg.gradle.java.installations.auto-detect=false",
                        "-Porg.gradle.java.installations.auto-download=false")
                .build();

        assertEquals(TaskOutcome.SUCCESS, result.task(":uikaUpgradeCheck").getOutcome());
        assertEquals(System.getProperty("java.home"),
                Files.readString(Path.of(before + ".env")).trim(),
                "UIKA_JDK must stay the build JVM for a release it can serve");
        String args = Files.readString(Path.of(before + ".args"));
        assertTrue(args.contains("--jdk-release " + older),
                () -> "expected --jdk-release " + older + " from the toolchain's release: " + args);
        assertFalse(result.getOutput().contains("uika: reading ct.sym from"),
                () -> "the check switched away from the build JVM:\n" + result.getOutput());
    }

    /// A JDK newer than this JVM, installed where Gradle can be pointed at it. CI exports one
    /// as JAVA_HOME_<n>_<arch> (the runner image does, for every JDK it ships), so on CI a
    /// missing one is a failure rather than a skip.
    private static UpgradeCheckTask.CompilerJdk newerJdk() throws IOException {
        var current = Runtime.version().feature();
        var roots = new java.util.ArrayList<Path>();
        for (var entry : System.getenv().entrySet()) {
            if (entry.getKey().startsWith("JAVA_HOME_") && !entry.getValue().isBlank()) {
                roots.add(Path.of(entry.getValue()));
            }
        }
        var home = Path.of(System.getProperty("user.home"));
        for (String dir : List.of(".gradle/jdks", ".local/share/mise/installs/java", ".jdks",
                ".sdkman/candidates/java")) {
            roots.add(home.resolve(dir));
        }
        roots.add(Path.of("/Library/Java/JavaVirtualMachines"));
        roots.add(Path.of("/usr/lib/jvm"));
        for (Path root : roots) {
            if (!Files.isDirectory(root)) {
                continue;
            }
            java.util.Optional<UpgradeCheckTask.CompilerJdk> found;
            try (var walk = Files.walk(root, 4)) {
                found = walk
                        .filter(p -> Files.isRegularFile(p.resolve("lib").resolve("ct.sym")))
                        .map(p -> new UpgradeCheckTask.CompilerJdk(
                                p.toString(), Objects.requireNonNullElse(UikaCli.installedRelease(p), 0)))
                        .filter(jdk -> jdk.feature() > current)
                        .findFirst();
            } catch (java.io.UncheckedIOException unreadable) {
                // One unreadable directory under a root must not end the search.
                continue;
            }
            if (found.isPresent()) {
                return found.get();
            }
        }
        if (System.getenv("CI") != null) {
            throw new AssertionError("no JDK newer than " + current + " on this runner; JAVA_HOME_* are: "
                    + System.getenv().keySet().stream().filter(k -> k.startsWith("JAVA_HOME_")).toList());
        }
        Assumptions.abort("no JDK newer than " + current + " installed here");
        throw new AssertionError("unreachable");
    }

    /// The root tasks have no data dependencies on each other, so a single invocation must
    /// order the check after the dump that writes its after file (mustRunAfter). Without
    /// the ordering the check could start first and fail on the missing input.
    @Test
    void singleInvocationRunsDumpBeforeCheck() throws Exception {
        var afterDump = projectDir.resolve("after-dump.json");
        var result = GradleRunner.create()
                .withProjectDir(projectDir.toFile())
                .withArguments(
                        "uikaDumpClasspath",
                        "uikaUpgradeCheck",
                        "--stacktrace",
                        "-PuikaOutput=" + afterDump,
                        "-PuikaBefore=" + before,
                        "-PuikaAfter=" + afterDump,
                        "-PuikaCliVersion=" + CLEAN_VERSION)
                .withPluginClasspath()
                .forwardOutput()
                .build();

        assertEquals(TaskOutcome.SUCCESS, result.task(":uikaDumpClasspath").getOutcome());
        assertEquals(TaskOutcome.SUCCESS, result.task(":uikaUpgradeCheck").getOutcome());
        List<String> order = result.getTasks().stream().map(BuildTask::getPath).toList();
        assertTrue(order.indexOf(":uikaDumpClasspath") < order.indexOf(":uikaUpgradeCheck"),
                () -> "the check ran before the dump: " + order);
    }

    /// The check invocation is configuration-cache compatible: the CLI jar's detached
    /// configuration is wired at configuration time, and a reused entry still runs the CLI.
    @Test
    void configurationCacheReusesUpgradeCheck() throws Exception {
        // The draft/log properties are set on purpose: getDraftExcludeFile must stay
        // @Internal, and this second-run-still-executes assertion is the regression guard
        // for it — an @OutputFile here registered an output, made the second invocation
        // UP-TO-DATE, and silently skipped the whole check. Without the property set the
        // task has no output files either way and the guard asserts nothing.
        Path logDir = Files.createDirectories(projectDir.resolve("cc-load-logs"));
        var draft = projectDir.resolve("cc-draft.toml");
        String[] args = {
                "uikaUpgradeCheck",
                "--configuration-cache",
                "--stacktrace",
                "-PuikaBefore=" + before,
                "-PuikaAfter=" + after,
                "-PuikaCliVersion=" + CLEAN_VERSION,
                "-PuikaJfr=" + logDir,
                "-PuikaDraftExcludeFile=" + draft};
        var first = runner(CLEAN_VERSION)
                .withArguments(args)
                .build();
        assertEquals(TaskOutcome.SUCCESS, first.task(":uikaUpgradeCheck").getOutcome());
        assertTrue(first.getOutput().contains("Configuration cache entry stored"),
                () -> "no configuration cache entry was stored:\n" + first.getOutput());
        assertTrue(Files.exists(Path.of(before + ".marker")), "stub binary was not executed");

        Files.delete(Path.of(before + ".marker"));
        var second = runner(CLEAN_VERSION)
                .withArguments(args)
                .build();
        assertEquals(TaskOutcome.SUCCESS, second.task(":uikaUpgradeCheck").getOutcome());
        assertTrue(second.getOutput().contains("Configuration cache entry reused"),
                () -> "the configuration cache entry was not reused:\n" + second.getOutput());
        assertTrue(Files.exists(Path.of(before + ".marker")),
                "stub binary was not executed on the cache-reuse run");
    }

    /// Every check setting is written once in the uika extension and reaches the CLI.
    @Test
    void extensionSettingsReachTheCli() throws Exception {
        Path logDir = Files.createDirectories(projectDir.resolve("load-logs"));
        writeBuildScriptWithExtension("""
                uika {
                    jdkRelease = 11
                    mergedClasspath = true
                    classLoadLogs.from("load-logs")
                    draftExcludeFile = layout.projectDirectory.file("uika-draft.toml")
                }
                """);

        var result = runner(CLEAN_VERSION).build();

        assertEquals(TaskOutcome.SUCCESS, result.task(":uikaUpgradeCheck").getOutcome());
        String args = Files.readString(Path.of(before + ".args"));
        assertTrue(args.contains("--jdk-release 11"), () -> "jdkRelease was not forwarded: " + args);
        assertTrue(args.contains("--merged-classpath"), () -> "mergedClasspath was not forwarded: " + args);
        assertTrue(args.contains("--class-load-log " + logDir.toRealPath()),
                () -> "classLoadLogs was not forwarded: " + args);
        assertTrue(args.contains("--draft-exclude-file " + projectDir.toRealPath().resolve("uika-draft.toml")),
                () -> "draftExcludeFile was not forwarded: " + args);
    }

    /// A -Puika* property is the one-off override, so it wins over the extension. A task
    /// value used to beat the property instead, which a CI script could not see.
    @Test
    void propertiesWinOverTheExtension() throws Exception {
        Path committed = write(projectDir.resolve("uika-exclude.toml"), "");
        Path oneOff = write(projectDir.resolve("uika-one-off.toml"), "");
        writeBuildScriptWithExtension("""
                uika {
                    failOn = "reachable"
                    jdkRelease = 17
                    mergedClasspath = true
                    excludeFiles.from("uika-exclude.toml")
                }
                """);

        runner(CLEAN_VERSION)
                .withArguments(
                        "uikaUpgradeCheck",
                        "--stacktrace",
                        "-PuikaBefore=" + before,
                        "-PuikaAfter=" + after,
                        "-PuikaCliVersion=" + CLEAN_VERSION,
                        "-PuikaFailOn=never",
                        "-PuikaJdkRelease=11",
                        "-PuikaMergedClasspath=false",
                        "-PuikaExcludeFile=" + oneOff)
                .build();

        String args = Files.readString(Path.of(before + ".args"));
        assertTrue(args.contains("--fail-on never"), () -> "-PuikaFailOn lost: " + args);
        assertTrue(args.contains("--jdk-release 11"), () -> "-PuikaJdkRelease lost: " + args);
        assertFalse(args.contains("--merged-classpath"), () -> "-PuikaMergedClasspath lost: " + args);
        assertTrue(args.contains("--exclude-file " + oneOff), () -> "-PuikaExcludeFile lost: " + args);
        assertFalse(args.contains(committed.getFileName().toString()),
                () -> "-PuikaExcludeFile must replace the extension's files: " + args);
    }

    /// The property replaces the extension's files, so a blank one must not count, or a CI
    /// interpolation of an unset input would silently drop the committed excludes.
    @Test
    void aBlankExcludeFilePropertyKeepsTheExtensionFiles() throws Exception {
        write(projectDir.resolve("uika-exclude.toml"), "");
        writeBuildScriptWithExtension("""
                uika {
                    excludeFiles.from("uika-exclude.toml")
                }
                """);

        runner(CLEAN_VERSION)
                .withArguments(
                        "uikaUpgradeCheck",
                        "--stacktrace",
                        "-PuikaBefore=" + before,
                        "-PuikaAfter=" + after,
                        "-PuikaCliVersion=" + CLEAN_VERSION,
                        "-PuikaExcludeFile=")
                .build();

        String args = Files.readString(Path.of(before + ".args"));
        assertTrue(args.contains("--exclude-file ") && args.contains("uika-exclude.toml"),
                () -> "a blank -PuikaExcludeFile dropped the extension's files: " + args);
    }

    /// The extension's values are stored in the configuration cache entry, and a reused
    /// entry still hands them to the CLI.
    @Test
    void configurationCacheKeepsExtensionSettings() throws Exception {
        writeBuildScriptWithExtension("""
                uika {
                    failOn = "reachable"
                    jdkRelease = 11
                }
                """);
        String[] args = {
                "uikaUpgradeCheck",
                "--configuration-cache",
                "--stacktrace",
                "-PuikaBefore=" + before,
                "-PuikaAfter=" + after,
                "-PuikaCliVersion=" + CLEAN_VERSION};

        var first = runner(CLEAN_VERSION).withArguments(args).build();
        assertTrue(first.getOutput().contains("Configuration cache entry stored"),
                () -> "no configuration cache entry was stored:\n" + first.getOutput());
        Files.delete(Path.of(before + ".args"));

        var second = runner(CLEAN_VERSION).withArguments(args).build();
        assertTrue(second.getOutput().contains("Configuration cache entry reused"),
                () -> "the configuration cache entry was not reused:\n" + second.getOutput());
        String sent = Files.readString(Path.of(before + ".args"));
        assertTrue(sent.contains("--fail-on reachable") && sent.contains("--jdk-release 11"),
                () -> "the reused entry lost the extension's settings: " + sent);
    }

    @Test
    void aMissingDumpIsNamedByItsProperty() {
        var result = GradleRunner.create()
                .withProjectDir(projectDir.toFile())
                .withArguments("uikaUpgradeCheck", "-PuikaCliVersion=" + CLEAN_VERSION)
                .withPluginClasspath()
                .forwardOutput()
                .buildAndFail();

        assertTrue(result.getOutput().contains("pass -PuikaBefore=<file> -PuikaAfter=<file>"),
                () -> "a missing dump was not reported with the knobs to set:\n" + result.getOutput());
    }

    /// A CI step that computed only the base branch's dump passes -PuikaBefore alone.
    @Test
    void aMissingAfterDumpFailsEvenWhenTheBeforeDumpIsGiven() {
        var result = GradleRunner.create()
                .withProjectDir(projectDir.toFile())
                .withArguments("uikaUpgradeCheck",
                        "-PuikaBefore=" + before,
                        "-PuikaCliVersion=" + CLEAN_VERSION)
                .withPluginClasspath()
                .forwardOutput()
                .buildAndFail();

        assertTrue(result.getOutput().contains("uika upgrade-check needs both dumps"),
                () -> "a missing after dump was not reported:\n" + result.getOutput());
    }

    @Test
    void violationExitCodeFailsTheBuild() {
        var result = runner(VIOLATION_VERSION).buildAndFail();

        assertTrue(result.getOutput().contains("VIOLATION in stub.jar"),
                () -> "CLI violation report did not reach the build log:\n" + result.getOutput());
        assertTrue(result.getOutput().contains("broken references"),
                () -> "unexpected failure output:\n" + result.getOutput());
    }

    /// Exit 2 is the CLI could not run, not a finding: a flag it rejected, a dump it could
    /// not open. Both codes fail the build, so only the MESSAGE separates them, and
    /// reporting "found broken references" for an unreadable dump sends the reader looking
    /// for a break that was never found. Every integration maps the two apart the same way
    /// and, until this, only Maven's had a test for the second one.
    @Test
    void cliErrorExitCodeFailsWithItsOwnMessage() {
        var result = runner(CLI_ERROR_VERSION).buildAndFail();

        assertTrue(result.getOutput().contains("error: cannot open before.json"),
                () -> "the CLI's own error did not reach the build log:\n" + result.getOutput());
        assertTrue(result.getOutput().contains("failed with exit code 2"),
                () -> "exit 2 was not reported as a CLI error:\n" + result.getOutput());
        assertFalse(result.getOutput().contains("found broken references"),
                () -> "exit 2 was misreported as findings:\n" + result.getOutput());
    }

    /// UIKA_CLI_PATH short-circuits resolution entirely, so a build can run air-gapped or
    /// against a locally built binary. Without it the four resolver-based plugins had no way
    /// to name a binary at all. No repository, no version and no classifier are involved,
    /// which is why this asserts against a version that was never published.
    @Test
    void cliPathEnvironmentVariableSkipsResolution() throws Exception {
        Assumptions.assumeFalse(
                System.getProperty("os.name", "").toLowerCase().contains("windows"),
                "this stub is a shell script, standing in for an executable");
        var binary = projectDir.resolve("uika-stub.sh");
        Files.writeString(binary, """
                #!/bin/sh
                echo "$@" > "$3.args"
                echo "uika-stub: dependency changes: 0"
                exit 0
                """);
        assertTrue(binary.toFile().setExecutable(true), "could not make the stub executable");

        var result = GradleRunner.create()
                .withProjectDir(projectDir.toFile())
                .withArguments(
                        "uikaUpgradeCheck",
                        "--stacktrace",
                        "-PuikaBefore=" + before,
                        "-PuikaAfter=" + after,
                        // Never published to the stub repository: resolving it would fail.
                        "-PuikaCliVersion=0.0.0-never-published")
                .withPluginClasspath()
                .withEnvironment(Map.of(
                        "UIKA_CLI_PATH", binary.toString(),
                        // TestKit replaces the whole environment, and Gradle's daemon needs
                        // these two to start.
                        "PATH", System.getenv("PATH"),
                        "HOME", System.getProperty("user.home")))
                .forwardOutput()
                .build();

        assertEquals(TaskOutcome.SUCCESS,
                Objects.requireNonNull(result.task(":uikaUpgradeCheck")).getOutcome());
        assertTrue(Files.exists(Path.of(before + ".args")),
                "the binary named by UIKA_CLI_PATH did not run");
    }

    /// TestKit loads the plugin from its classes directory, which carries no manifest, so
    /// there is no Implementation-Version to default the CLI version from and an absent
    /// -PuikaCliVersion has to fail naming the knob. A repackaged plugin jar looks the same.
    @Test
    void anUnknownCliVersionIsReportedBeforeResolving() {
        var result = GradleRunner.create()
                .withProjectDir(projectDir.toFile())
                .withArguments(
                        "uikaUpgradeCheck",
                        "--stacktrace",
                        "-PuikaBefore=" + before,
                        "-PuikaAfter=" + after)
                .withPluginClasspath()
                .forwardOutput()
                .buildAndFail();

        assertTrue(result.getOutput().contains(
                        "uika-cli version is unknown; pass -PuikaCliVersion=<version>"),
                () -> "an absent version was not reported with the knob to set:\n"
                        + result.getOutput());
    }

    /// The jar's detached configuration is wired after evaluation from the version that is
    /// final then. The task graph becoming ready is the one window left between that wiring
    /// and execution, where the extension can still be set. A version arriving there is
    /// present with no configuration behind it, and the action has to say which version it
    /// could not resolve rather than fail on an empty file set.
    @Test
    void aVersionSetAfterWiringIsReportedAsUnresolved() throws Exception {
        write(projectDir.resolve("build.gradle.kts"), """
                plugins {
                    id("net.exoego.uika")
                }

                repositories {
                    maven {
                        url = uri("%s")
                        metadataSources { artifact() }
                    }
                }

                gradle.taskGraph.whenReady {
                    uika.cliVersion.set("%s")
                }
                """.formatted(repoDir.toUri(), CLEAN_VERSION));

        var result = GradleRunner.create()
                .withProjectDir(projectDir.toFile())
                .withArguments(
                        "uikaUpgradeCheck",
                        "--stacktrace",
                        "-PuikaBefore=" + before,
                        "-PuikaAfter=" + after)
                .withPluginClasspath()
                .forwardOutput()
                .buildAndFail();

        assertTrue(result.getOutput().contains(
                        "uika-cli " + CLEAN_VERSION + " did not resolve to a jar"),
                () -> "a late version was not reported as unresolved:\n" + result.getOutput());
    }

    /// The default CLI version is the plugin's own, read from the jar's Implementation-Version
    /// so that one coordinate bump moves both. TestKit's classes directory has no manifest, so
    /// this test alone loads the built jar, publishes a stub at whatever version its manifest
    /// names, and runs the check with no -PuikaCliVersion.
    @Test
    void cliVersionDefaultsToThePluginsOwnVersion() throws Exception {
        var jar = Path.of(System.getProperty("uika.plugin.jar"));
        String own;
        try (var jarFile = new java.util.jar.JarFile(jar.toFile())) {
            own = jarFile.getManifest().getMainAttributes().getValue("Implementation-Version");
        }
        assertNotNull(own, "the plugin jar carries no Implementation-Version: " + jar);
        publishStubCli(own, "uika-stub: running the plugin's own version", 0);

        var result = GradleRunner.create()
                .withProjectDir(projectDir.toFile())
                .withArguments(
                        "uikaUpgradeCheck",
                        "--stacktrace",
                        "-PuikaBefore=" + before,
                        "-PuikaAfter=" + after)
                .withPluginClasspath(List.of(jar.toFile()))
                .forwardOutput()
                .build();

        assertEquals(TaskOutcome.SUCCESS,
                Objects.requireNonNull(result.task(":uikaUpgradeCheck")).getOutcome());
        assertTrue(result.getOutput().contains("uika-stub: running the plugin's own version"),
                () -> "the stub published at " + own + " did not run:\n" + result.getOutput());
    }

    /// A regular file that is not a recording is refused while the plugin applies: handed
    /// to JFR as a filename it would make every test JVM abort at startup with an error that
    /// never mentions uika.
    @Test
    void aRegularFileThatIsNotARecordingIsRejectedAsTheJfrValue() throws Exception {
        var notes = Files.writeString(projectDir.resolve("notes.txt"), "not a recording\n");

        var result = GradleRunner.create()
                .withProjectDir(projectDir.toFile())
                .withArguments("tasks", "-PuikaJfr=" + notes)
                .withPluginClasspath()
                .forwardOutput()
                .buildAndFail();

        assertTrue(result.getOutput().contains("-PuikaJfr must name a directory"),
                () -> "a regular file was not refused as the JFR value:\n" + result.getOutput());
        assertTrue(result.getOutput().contains(notes.toString()),
                () -> "the refusal does not name the file:\n" + result.getOutput());
    }

    /// Under the build cache a Test task that recorded once would be served from the cache
    /// on the next run, and an unchanged one would be up to date. Neither forks a JVM, so a
    /// collect run would upload nothing with no symptom. The injected task therefore never
    /// caches and never goes up to date: two runs under --build-cache both fork, and each
    /// leaves its own recording in the directory.
    @Test
    void testJvmsRecordOnEveryRunUnderTheBuildCache() throws Exception {
        var logDir = projectDir.resolve("load-logs");
        write(projectDir.resolve("build.gradle.kts"), """
                plugins {
                    java
                    id("net.exoego.uika")
                }

                dependencies {
                    testImplementation(files(%s))
                }

                tasks.test {
                    useJUnitPlatform()
                }
                """.formatted(junitJarsLiteral()));
        write(projectDir.resolve("src/test/java/example/ProbeTest.java"), """
                package example;

                import org.junit.jupiter.api.Test;

                class ProbeTest {
                    @Test
                    void loads() {
                        new Object();
                    }
                }
                """);
        String[] args = {"test", "--build-cache", "--stacktrace", "-PuikaJfr=" + logDir};

        var first = GradleRunner.create()
                .withProjectDir(projectDir.toFile())
                .withArguments(args)
                .withPluginClasspath()
                .forwardOutput()
                .build();
        assertEquals(TaskOutcome.SUCCESS, Objects.requireNonNull(first.task(":test")).getOutcome());
        assertEquals(1, recordingsIn(logDir), "the test JVM did not record into " + logDir);

        var second = GradleRunner.create()
                .withProjectDir(projectDir.toFile())
                .withArguments(args)
                .withPluginClasspath()
                .forwardOutput()
                .build();
        assertEquals(TaskOutcome.SUCCESS, Objects.requireNonNull(second.task(":test")).getOutcome(),
                "a cached or up-to-date test forks no JVM and records nothing");
        assertEquals(2, recordingsIn(logDir), "the second run did not record into " + logDir);
    }

    /** The JUnit jars this test JVM runs on, as a Kotlin argument list for {@code files()}. */
    private static String junitJarsLiteral() throws ClassNotFoundException {
        var jars = new java.util.LinkedHashSet<String>();
        for (String name : List.of(
                "org.junit.jupiter.api.Test",
                "org.junit.jupiter.engine.JupiterTestEngine",
                "org.junit.platform.engine.TestEngine",
                "org.junit.platform.launcher.Launcher",
                "org.junit.platform.commons.JUnitException",
                "org.opentest4j.AssertionFailedError")) {
            var location = Class.forName(name).getProtectionDomain().getCodeSource().getLocation();
            jars.add("\"" + Path.of(location.getPath()).toString().replace("\\", "\\\\") + "\"");
        }
        return String.join(", ", jars);
    }

    private static long recordingsIn(Path dir) throws IOException {
        try (var files = Files.list(dir)) {
            return files.filter(net.exoego.uika.plugin.core.JfrEvidence::isRecording).count();
        }
    }

    private void writeBuildScriptWithExtension(String extension) throws IOException {
        write(projectDir.resolve("build.gradle.kts"), """
                plugins {
                    id("net.exoego.uika")
                }

                repositories {
                    maven {
                        url = uri("%s")
                        metadataSources { artifact() }
                    }
                }

                """.formatted(repoDir.toUri()) + extension);
    }

    private GradleRunner runner(String cliVersion) {
        return GradleRunner.create()
                .withProjectDir(projectDir.toFile())
                .withArguments(
                        "uikaUpgradeCheck",
                        "--stacktrace",
                        "-PuikaBefore=" + before,
                        "-PuikaAfter=" + after,
                        "-PuikaCliVersion=" + cliVersion)
                .withPluginClasspath()
                .forwardOutput();
    }

    /** Lays out repoDir like a Maven repository: net/exoego/uika/uika-cli/<v>/uika-cli-<v>-jvm.jar. */
    private void publishStubCli(String version, String line, int exit) throws IOException {
        StubCli.writeJar(repoDir.resolve("net/exoego/uika/uika-cli/" + version
                + "/uika-cli-" + version + "-" + UikaCli.JAR_CLASSIFIER + ".jar"), line, exit);
    }

    private static Path write(Path path, String text) throws IOException {
        Files.createDirectories(path.getParent());
        return Files.writeString(path, text, StandardCharsets.UTF_8);
    }
}
