#!/bin/sh
# One CodSpeed benchmark workload, by name. codspeed.yml calls this once per benchmark.
#
# Every workload but `launcher` runs the jar the way the build-tool plugins do: the
# launcher's flags passed by hand and -Duika.child=true, so the number does not include a
# second JVM boot. The flags are the ones Launcher.flags in cli-java picks for each
# workload; keep them in step with it. `launcher` runs the shipped `java -jar` form, so a
# change to the launcher itself shows up there.
set -eu

here=$(cd "$(dirname "$0")" && pwd)
root=$(cd "$here/../.." && pwd)
inputs="$here/build/inputs"
jar="$root/cli-java/build/libs/uika-cli-${UIKA_VERSION:-0.0.0-dev}.jar"
JAVA=${JAVA:-java}

for f in "$jar" "$inputs/large-classpath"; do
    if [ ! -e "$f" ]; then
        echo "bench: $f is missing, run 'make bench-inputs' first" >&2
        exit 2
    fi
done

old="$inputs/coroutines-old/kotlinx-coroutines-core-jvm-1.7.1.jar"
new="$inputs/coroutines-new/kotlinx-coroutines-core-jvm-1.11.0.jar"
ktor_io="$inputs/ktor-io/ktor-io-jvm-2.3.13.jar"
large=$(find "$inputs/large-classpath" -name '*.jar' | LC_ALL=C sort | tr '\n' ':' | sed 's/:$//')

# The large classpath is about 200 jars: under the launcher's 800-target line for a library
# check, so it gets C1 only, and over its 150-target line for a JDK pair.
flags="-XX:+UseSerialGC -Xmn32m -XX:-UsePerfData -Xshare:auto -Duika.child=true"
c1="$flags -XX:TieredStopAtLevel=1"

# Violations are the expected outcome of these inputs, so --fail-on never keeps the exit
# code at 0. Reports go to /dev/null so that terminal output is not part of the measure.
case "${1:-}" in
    check-small)
        exec $JAVA $c1 -jar "$jar" check --fail-on never \
            --old "$old" --new "$new" --classpath "$ktor_io" >/dev/null ;;
    check-large)
        exec $JAVA $c1 -jar "$jar" check --fail-on never \
            --old "$old" --new "$new" --classpath "$large" >/dev/null ;;
    check-jdk-upgrade)
        exec $JAVA $flags -jar "$jar" check --fail-on never \
            --jdk-release-old 11 --jdk-release-new 17 --classpath "$large" >/dev/null ;;
    diff)
        exec $JAVA $c1 -jar "$jar" diff "$old" "$new" >/dev/null ;;
    launcher)
        exec $JAVA -jar "$jar" check --fail-on never \
            --old "$old" --new "$new" --classpath "$ktor_io" >/dev/null ;;
    *)
        echo "usage: $0 check-small|check-large|check-jdk-upgrade|diff|launcher" >&2
        exit 2 ;;
esac
