#!/usr/bin/env bash
# Runs a part of the benchmark suite and records its results as JSON in
#   benchmarks/results/<yyyy-mm-dd>-<label>-<what>.json
# with the environment of the run next to it, in <...>.env.json. See benchmarks/README.md.
#
#   benchmarks/scripts/record.sh <what> <label> [options passed on]
#
# <what>:
#   suite           every JMH benchmark, with the settings of their annotations
#   http            HttpEndToEndBenchmark: the four HTTP cases, throughput and latency percentiles
#   compare-5x      the HTTP cases that 5.x has (api=graphql-bean, accept=application/json), on 6.0
#                   (<...>-compare-5x-6.0.json) and on 5.x with benchmarks/v5 (<...>-compare-5x-5.x.json)
#   startup-jvm     the startup harness: time to first response and RSS of the application on the JVM
#   startup-native  the same for a native image of the application, built with GraalVM native-image
#
# The options are JMH options for the JMH parts (such as -f 5 -prof gc, or -p query=list) and
# harness options for the startup parts (such as --runs 30 --api code-first). Environment:
#   RESULTS_DIR     where to write, instead of benchmarks/results
#   JAVA_OPTS       JVM options of the application of startup-jvm, such as -Xmx512m
#   SMOKE=1         proves that the part runs, with 1 fork and 1 short iteration (or 2 startup runs);
#                   the numbers mean nothing, so write them to a RESULTS_DIR of their own
set -euo pipefail

if [[ $# -lt 2 ]]; then
    sed -n '2,24p' "$0" | sed 's/^# \{0,1\}//'
    exit 2
fi
what=$1
label=$2
shift 2

root=$(cd "$(dirname "$0")/../.." && pwd)
results=${RESULTS_DIR:-$root/benchmarks/results}
mkdir -p "$results"
# absolute, so that the 6.0 run and the 5.x JavaExec, which runs in benchmarks/v5, write to the same place
results=$(cd "$results" && pwd)
prefix="$results/$(date +%Y-%m-%d)-$label-$what"
gradle=("$root/gradlew" -q -p "$root")
# only SMOKE=1 selects the short run: SMOKE=0, or no SMOKE, records a full one
smoke=false
if [[ "${SMOKE:-}" == "1" ]]; then
    smoke=true
fi
jmh_smoke=()
harness_smoke=()
if [[ "$smoke" == "true" ]]; then
    jmh_smoke=(-f 1 -wi 1 -i 1 -w 1s -r 1s)
    harness_smoke=(--runs 2 --discard 0 --load 10)
fi

environment() {
    local out=$1
    # the JVM that produced the scores, which JMH records in each of its results: a forked JVM, or
    # the JDK of a Gradle JavaExec, may not be the java on the PATH
    local jmh_result=${2:-}
    local java jvm=""
    if [[ -n "$jmh_result" && -s "$jmh_result" ]] && jq -e 'type == "array" and length > 0' "$jmh_result" > /dev/null 2>&1; then
        java=$(jq -r '.[0] | [.vmName, .jdkVersion, .vmVersion] | map(select(. != null)) | join(" ")' "$jmh_result")
        jvm=$(jq -r '.[0].jvm // ""' "$jmh_result")
    else
        java=$(java -version 2>&1 | head -1)
    fi
    # jq encodes each value, so that a label or a version with a quote or a backslash in it is
    # recorded as it is
    jq -n \
        --arg run_label "$label" \
        --arg what "$what" \
        --arg date "$(date -u +%Y-%m-%dT%H:%M:%SZ)" \
        --arg commit "$(git -C "$root" rev-parse HEAD 2>/dev/null || echo unknown)" \
        --arg os "$(uname -srm)" \
        --argjson processors "$(getconf _NPROCESSORS_ONLN 2>/dev/null || echo 0)" \
        --arg java "$java" \
        --arg jvm "$jvm" \
        --argjson smoke "$smoke" \
        '{label: $run_label, what: $what, date: $date, commit: $commit, os: $os, processors: $processors, java: $java}
            + (if $jvm == "" then {} else {jvm: $jvm} end) + {smoke: $smoke}' \
        > "$out"
}

# the archive that :benchmarks:jmhJar writes, with the fixed name that benchmarks/build.gradle gives it
jmh_jar="$root/benchmarks/build/libs/benchmarks-jmh.jar"

run_jmh() {
    local out=$1
    shift
    # a step of its own, so that a failed build stops the script before it runs an older archive
    "${gradle[@]}" :benchmarks:jmhJar
    java -jar "$jmh_jar" -foe true -rf json -rff "$out" ${jmh_smoke[@]+"${jmh_smoke[@]}"} "$@"
    environment "${out%.json}.env.json" "$out"
    echo "Wrote $out"
}

harness() {
    local out=$1
    shift
    java -cp "$root/benchmarks/app/build/classes/java/harness" io.micronaut.graphql.benchmarks.app.StartupHarness \
        --label "$label" --out "$out" ${harness_smoke[@]+"${harness_smoke[@]}"} "$@"
    environment "${out%.json}.env.json"
}

case $what in
    suite)
        run_jmh "$prefix.json" "$@"
        ;;
    http)
        run_jmh "$prefix.json" HttpEndToEnd "$@"
        ;;
    compare-5x)
        run_jmh "$prefix-6.0.json" HttpEndToEnd -p api=graphql-bean -p accept=application/json "$@"
        # the arguments one per line in a file, which benchmarks/v5/build.gradle reads, so that each
        # keeps its boundaries, as one with spaces such as -jvmArgsAppend '-Xms512m -Xmx512m' must;
        # the result file is passed on its own, so that a path with spaces works
        v5_args_file=$(mktemp)
        trap 'rm -f "$v5_args_file"' EXIT
        printf '%s\n' HttpEndToEnd -p api=graphql-bean -p accept=application/json -foe true -rf json \
            ${jmh_smoke[@]+"${jmh_smoke[@]}"} "$@" > "$v5_args_file"
        "$root/gradlew" -q -p "$root/benchmarks/v5" jmh -Pjmh.argsFile="$v5_args_file" -Pjmh.resultFile="$prefix-5.x.json"
        environment "$prefix-5.x.env.json" "$prefix-5.x.json"
        echo "Wrote $prefix-5.x.json"
        ;;
    startup-jvm)
        "${gradle[@]}" :benchmarks-app:installDist :benchmarks-app:harnessClasses
        # java itself, not the start script, so that the time is the JVM's and the RSS is its process's
        # shellcheck disable=SC2086
        harness "$prefix.json" "$@" -- java ${JAVA_OPTS:-} -cp "$root/benchmarks/app/build/install/benchmarks-app/lib/*" \
            io.micronaut.graphql.benchmarks.app.Application
        ;;
    startup-native)
        if ! command -v native-image > /dev/null && [[ ! -x "${GRAALVM_HOME:-${JAVA_HOME:-}}/bin/native-image" ]]; then
            echo "native-image not found: use a GraalVM JDK, for example 'sdk use java <version>-graal'" >&2
            exit 1
        fi
        "${gradle[@]}" :benchmarks-app:nativeCompile :benchmarks-app:harnessClasses
        harness "$prefix.json" "$@" -- "$root/benchmarks/app/build/native/nativeCompile/benchmarks-app"
        ;;
    *)
        echo "Unknown part: $what" >&2
        exit 2
        ;;
esac
