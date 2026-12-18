// Downloads the pinned inputs the CodSpeed benchmarks in codspeed.yml scan, so every run
// measures the same jars whatever the local Gradle cache holds. `make bench-inputs` runs it.
plugins {
    base
}

repositories {
    mavenCentral()
}

// The canonical case from BENCHMARKS.md: ktor-io 2.3.13 calls
// EventLoopKt.processNextEventInCurrentThread(), which coroutines 1.11.0 removed.
val coroutinesOld by configurations.creating { isTransitive = false }
val coroutinesNew by configurations.creating { isTransitive = false }
val ktorIo by configurations.creating { isTransitive = false }

// A large real classpath: ktor (which calls into coroutines), Spring Boot and Spark, a few
// hundred jars with many duplicate and shaded classes. Coroutines itself is left out
// because it is the library the check compares.
val largeClasspath by configurations.creating {
    exclude(group = "org.jetbrains.kotlinx", module = "kotlinx-coroutines-core-jvm")
    exclude(group = "org.jetbrains.kotlinx", module = "kotlinx-coroutines-core")
}

dependencies {
    coroutinesOld("org.jetbrains.kotlinx:kotlinx-coroutines-core-jvm:1.7.1")
    coroutinesNew("org.jetbrains.kotlinx:kotlinx-coroutines-core-jvm:1.11.0")
    ktorIo("io.ktor:ktor-io-jvm:2.3.13")

    largeClasspath("io.ktor:ktor-server-netty-jvm:2.3.13")
    largeClasspath("io.ktor:ktor-client-cio-jvm:2.3.13")
    largeClasspath("org.springframework.boot:spring-boot-starter-web:3.3.5")
    largeClasspath("org.apache.spark:spark-sql_2.13:3.5.3")
}

val inputsDir = layout.buildDirectory.dir("inputs")

val stageJars = listOf(
    "coroutines-old" to coroutinesOld,
    "coroutines-new" to coroutinesNew,
    "ktor-io" to ktorIo,
    "large-classpath" to largeClasspath,
).map { (name, configuration) ->
    tasks.register<Sync>("stage-$name") {
        from(configuration)
        into(inputsDir.map { it.dir(name) })
    }
}

tasks.register("stage") {
    dependsOn(stageJars)
}
