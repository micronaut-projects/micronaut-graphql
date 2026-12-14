# Micronaut GraphQL benchmarks

JMH benchmarks of Micronaut GraphQL 6. Each one answers a question that a user or a maintainer
of 6.0 has. The module is not published, is not part of `check`, and Sonar skips it.

## Layout

| Directory | Gradle project | Contents |
|---|---|---|
| `benchmarks/` | `:benchmarks` | The JMH benchmarks, in `src/jmh/java`, and in `src/portable/java` the classes that use no Micronaut GraphQL type, so that `benchmarks/v5` compiles them against 5.x: `HttpEndToEndBenchmark`, its `GraphQL` bean `PortableGraphQLFactory`, and `Queries`, the documents and their expected data. |
| `benchmarks/schema-first/` | `:benchmarks-schema-first` | The API schema first: the SDL in `src/main/resources/graphql/library.graphqls`, the annotated `LibraryApi`, and `HandWrittenWiring`, which wires the same SDL with `DataFetcher`s and `DataLoader`s. |
| `benchmarks/code-first/` | `:benchmarks-code-first` | The same API code first. The annotation processor generates `META-INF/graphql/schema.graphqls`, which is the same schema as `library.graphqls`. |
| `benchmarks/app/` | `:benchmarks-app` | The application of the startup harness, which runs on the JVM or as a native image, and the harness, `StartupHarness`, in `src/harness/java`. See [Startup and memory](#startup-and-memory). |

The two styles have to be separate modules, because the annotation processor decides between
schema first and code first for each module, by whether it has SDL files. Each benchmark starts an
application context with one API, chosen by `benchmark.api`, and sets `graphql.schema.locations`
to that API's SDL: both modules index their SDL, and the benchmark jar keeps only one of the two
index files.

The data is 100 authors with 3 books each. A book has 10 scalar properties (`id`, `title`, `pages`, `isbn`, `year`, `price`, `rating`, `language`, `available`, `publisher`). The methods that load related data stand for calls to
a backend. Each call is counted and costs a configurable amount of CPU.

## The benchmarks

Every benchmark checks its result in `@Setup` against data computed from how the data is defined,
not by the code under test. `StartupBenchmark` is the exception: it must stay cold, so the
untimed `@TearDown` of each invocation checks its result and closes its context. Every invocation fails if the query has unexpected errors, and
returns its result to JMH's blackhole.

| Benchmark | Question | Parameters |
|---|---|---|
| `ExecutorOverheadBenchmark` | What does `GraphQLExecutor` add to a query, over calling `GraphQL.executeAsync` on the same bean? `executor` uses the default configuration: no interceptor, no timeout, and a request that allows every operation type, so the executor neither restricts operations nor schedules a timeout. It builds the execution input and its context, gives each request a data loader registry, and maps errors. `executorWithPolicies` adds what applications commonly configure: a pass-through interceptor, a `graphql.execution.timeout` that is scheduled for each request, and a query-only request, as a `GET` sends, whose restriction is enforced. `graphQLExecuteAsync` calls the bean directly. | `query`: `trivial` (`{ ping }`), `nested` (3 levels, 10 authors × 3 books), `failing` (a field that throws an expected exception, whose message the configuration shows, so that errors are built and mapped) |
| `ResolverBindingBenchmark` | What do annotated resolvers bound at compile time (`@Query`, `@Field` with an argument, `@Batched`) cost, compared with the same schema wired by hand with `DataFetcher`s and a `DataLoaderRegistrar`? The query reads 100 books. | `binding`: `annotated` (resolvers run on the calling thread), `annotated-offload` (the default `graphql.schema.offload-blocking: true`, which runs blocking resolver methods on the blocking executor), `hand-written` |
| `NPlusOneBenchmark` | What does `@Batched` save on N+1? 100 authors, each with a list of books, resolved by one `@Batched` call or by 100 per-author calls. Each query counts its own backend calls, with a counter in its extensions that the resolver methods read from their `GraphQLRequest`, so the count holds with several threads (`-t`). Every query checks that it made exactly 1 or 100. The `backendCalls` and `queries` counters report them. | `resolver`: `batched`, `naive`. `callCost`: `Blackhole.consumeCPU` tokens per backend call. `0` measures the two instrumented resolver paths without backend work, not the data loader alone: the naive path also looks up the request's counter and increments it 100 times per query, the batched path once, so subtract that bookkeeping when reading it as the data loader's overhead. `10000` shows the saving when a call costs something. |
| `SchemaStyleBenchmark` | Does the same API cost more to build, or per query, schema first or code first? `buildGraphQL` creates a new `GraphQL` bean in a warm JVM: the SDL, the resolver binding, the executable schema and the bean listener. `query` runs the query of `ResolverBindingBenchmark`. | `style`: `schema-first`, `code-first`, `hand-written` (the baseline without annotated resolvers) |
| `StartupBenchmark` | How long from a cold JVM to the first result, in each style? It covers the context start, the `GraphQL` bean and one query, with one invocation in each of many forks. The score stops at the first result: checking it and closing the context happen in an untimed `@TearDown(Level.Invocation)`, which fails the run if the result is wrong. | `style`, as above |
| `DocumentCacheBenchmark` | What does the document cache (`graphql.execution.document-cache.enabled`) save on a repeated query, both single-threaded (`execute`) and under 4-thread contention (`executeContended`)? `@Setup` checks that the `GraphQL` bean really has the cache on or off. | `cache`: `true`, `false`. `query`: `trivial`, `nested`, `large` (the 5 KB document: a pretty-printed operation of 5.2 KB with 39 aliased fields in three shapes, 3 named fragments, field aliases and batched fields. `Queries` fails to load if it drops below 4.5 KB) |
| `HttpEndToEndBenchmark` | What throughput and what latency does an application have over HTTP, for the four cases: the trivial query, the 100-item list, N+1 with `@Batched` (100 authors and their books), and the 5 KB document? It sends `POST /graphql` through the embedded Netty server with the Micronaut HTTP client, over loopback. `throughput` reports operations per second. `latency` uses JMH's `SampleTime` mode, which times each request and reports the percentiles p50, p90, p95, p99, p99.9, p99.99 and p100. `@Setup` checks the data of the first response, and every request then checks that its body is the same. **Noisy**: see below. | `query`: `trivial`, `list`, `batched`, `large`. `api`: `schema-first` (the annotated API with the default configuration, which runs blocking resolver methods on the blocking executor), `schema-first-inline` (the same with `graphql.schema.offload-blocking: false`, so that they run on the event loop), `graphql-bean` (`PortableGraphQLFactory`, a `GraphQL` bean of the application's own with `DataFetcher`s and a `DataLoaderRegistry` bean, which also runs on 5.x). `accept`: `application/graphql-response+json`; pass `-p accept=application/json` for the other |
| `DataBindingBenchmark` | What do compile-time property fetching (`MicronautBeanPropertyDataFetcher` on the 100-item list, `books(first: 100)` with 10 scalars per book) and input object conversion (`InputConverter` on `countBooks(filter: ...)`) cost compared with hand-written resolvers, whose baseline reads the 10 properties with accessors of its own? | `style`: `schema-first`, `hand-written` |
| `PipelineFeaturesBenchmark` | What is the steady-state cost of Automatic Persisted Queries (`apq`), Micrometer metrics (`metrics`), and `@RolesAllowed` / `SecuredDataFetcher` checks (`secured`) on a trivial `@NonBlocking` query compared with the baseline? | `feature`: `baseline`, `apq`, `metrics`, `secured` |

## Running

First check that every benchmark runs and passes its checks. The numbers this prints mean nothing:

```
./gradlew :benchmarks:jmh -PjmhSmoke
```

Real numbers need a quiet machine: no build, IDE indexing, browser or other benchmarks running,
on AC power, with the same JDK each time. Each benchmark's annotations set its own forks,
warm-up and measurement, so a plain run uses them:

```
./gradlew :benchmarks:jmh
./gradlew :benchmarks:jmh -Pjmh.includes=NPlusOne,DocumentCache -Pjmh.profilers=gc
```

These Gradle properties override the annotations: `jmh.includes`, `jmh.excludes`, `jmh.fork`,
`jmh.warmupIterations`, `jmh.iterations`, `jmh.warmup`, `jmh.timeOnIteration`, `jmh.threads`,
`jmh.benchmarkMode`, `jmh.profilers`, `jmh.jvmArgsAppend` and `jmh.resultFormat`. Results go to
`benchmarks/build/results/jmh/`.

The benchmark jar takes JMH's own options, which is quicker when you run benchmarks again:

```
./gradlew :benchmarks:jmhJar
java -jar benchmarks/build/libs/benchmarks-*-jmh.jar ExecutorOverhead -prof gc -f 5 -wi 5 -i 10
java -jar benchmarks/build/libs/benchmarks-*-jmh.jar StartupBenchmark -f 30
java -jar benchmarks/build/libs/benchmarks-*-jmh.jar HttpEndToEnd -t 4
```

Some guidance:

- Use at least 3 forks, and compare results only when their error bars don't overlap.
- Add `-prof gc` and look at `gc.alloc.rate.norm`, the bytes allocated per query. It is far more
  stable than time on a busy machine, and it is often the clearer answer. That is especially true
  of the executor overhead and resolver comparisons.
- `StartupBenchmark` is a single-shot benchmark. Give it many forks (`-f 20` or more) and read
  the distribution, not only the mean.
- Record the JDK and the JIT. Oracle GraalVM compiles with Graal and other JDKs with C2, and
  the results differ.

## Startup and memory

`StartupBenchmark` measures the start of an application context inside a JVM that is already
running. The startup harness measures what a user sees: the time from starting the application's
process to its first response, and the process's memory, on the JVM or as a native image.

`:benchmarks-app` (`benchmarks/app/`) is an application with one of the APIs over HTTP, with the
default configuration: `schema-first` (the default), `code-first` or `hand-written`, chosen by
`BENCHMARK_API`. Its `harness` source set has `StartupHarness`, which is plain Java and not part of
the application. For each run it starts the application as a new process on a free port, sends
`POST /graphql` with the 100-item list until it answers with its data, and records:

- `timeToFirstResponseMs`: from starting the process to the first response with the data, so that
  it includes the start of the JVM, or of the native image;
- `rssKb`: the resident set size of the process right after that response, from
  `/proc/<pid>/status` on Linux and from `ps -o rss=` elsewhere, such as on macOS;
- `rssAfterLoadKb`: the RSS after `--load` more requests (1000 by default).

It writes each run, and the minimum, median, p90, maximum and mean of each figure, as JSON. On the
JVM:

```
./gradlew :benchmarks-app:installDist :benchmarks-app:harnessClasses
java -cp benchmarks/app/build/classes/java/harness io.micronaut.graphql.benchmarks.app.StartupHarness \
    --runs 20 --api schema-first --out startup-jvm.json \
    -- java -cp 'benchmarks/app/build/install/benchmarks-app/lib/*' io.micronaut.graphql.benchmarks.app.Application
```

The harness starts `java` itself rather than the start script, so that the process it measures is
the JVM's. JVM options, such as `-Xmx`, change the RSS: record the ones you use.

As a native image, which needs a GraalVM JDK with `native-image` (with SDKMAN, `sdk use java
<version>-graal`; `sdk list java` shows the GraalVM releases that are installed):

```
./gradlew :benchmarks-app:nativeCompile :benchmarks-app:harnessClasses
java -cp benchmarks/app/build/classes/java/harness io.micronaut.graphql.benchmarks.app.StartupHarness \
    --runs 20 --api schema-first --out startup-native.json \
    -- benchmarks/app/build/native/nativeCompile/benchmarks-app
```

The harness options are `--runs` (20), `--discard` (1: runs made first and left out, which warm the
file system cache), `--load` (1000), `--api` and `--label`. Close other applications: the first
response of a JVM depends on the free cores, and the RSS on the memory.

## What these benchmarks can't measure fairly

- **Executor versus `GraphQL.executeAsync`.** A bare `executeAsync` has no data loader registry,
  so it cannot run `@Batched` fields. The `nested` query therefore avoids them. Calling the bean
  directly is not a real alternative for an application with batched fields. The comparison shows
  what the executor costs, not what an application would save without it. Both paths use the same
  document cache.
- **Unexpected errors.** The executor logs each exception that it doesn't expect at `ERROR`,
  with the stack trace. That costs whatever the appender costs, which dwarfs the error mapping. So
  `failing` throws an exception that the configuration expects, which is not logged.
- **N+1.** The cost of a backend call is CPU work on the calling thread, not I/O latency. With
  asynchronous I/O, the 100 naive calls could overlap and close part of the gap. With the default
  offloading, each naive call would also hop threads. So the `10000` case shows the direction and
  rough size of the saving, not a database's.
- **Schema first versus code first.** Code first, the schema is generated when the module
  compiles, and the runtime then parses it like a written one. So the build time that the
  processor adds is not measured here. The two styles do the same work at runtime, and any
  difference is expected to be within the noise.
- **Startup.** `StartupBenchmark` includes the start of the application context, which is the same
  for every style. Its differences are small next to that and to the noise of single shots.
- **Document cache.** One document is repeated, so the cache always hits. The benchmark does not
  cover the hit rate of real traffic, which depends on whether clients use variables or inline
  their arguments, or the cost of eviction.
- **`annotated-offload`.** The JMH thread waits for the offloaded resolvers, which an event loop
  thread doesn't do in a server. The result is the cost of the thread hops, not of a server under
  load.
- **HTTP.** The client, the server's event loops and the blocking executor share the machine with
  the benchmark thread, so the throughput depends on the cores and on everything else that runs.
  It shows the order of magnitude, and the cost of HTTP and JSON next to the in-process numbers. It
  is not the capacity of a server. The latency percentiles are those of one client thread sending
  one request at a time, not of a server under a given load: use `-t` for concurrent clients. The
  `batched` case checks the data, but not the number of backend calls, which only the in-process
  `NPlusOneBenchmark` can count.

## Comparing with 5.x

This is mostly not feasible. 5.x has no `GraphQLExecutor`, no annotated resolvers, no `@Batched`,
no code-first schemas and no document cache. Benchmarks 1 to 5 measure features that only 6.0
has. They are written against the 6.0 API, under the 6.0 package `io.micronaut.graphql`, so they
don't compile against 5.x.

Only `HttpEndToEndBenchmark` with `api=ping` measures something that both versions have: a
`GraphQL` bean of the application's own, served over HTTP. That case is built from two classes,
`HttpEndToEndBenchmark` and `PingGraphQLFactory`, which use only Micronaut, GraphQL Java and JMH,
and no Micronaut GraphQL type. The same two files therefore compile against 5.x. The 5.x side is
not wired up in this repository. To build it, create a standalone Gradle project outside it:

```groovy
// build.gradle
plugins {
    id 'java'
}

repositories {
    mavenCentral()
}

dependencies {
    // the Micronaut core and serde versions of this repository's gradle/libs.versions.toml, so that
    // only Micronaut GraphQL and GraphQL Java differ
    def core = platform('io.micronaut:micronaut-core-bom:5.3.1')
    annotationProcessor(core)
    annotationProcessor('io.micronaut:micronaut-inject-java')
    annotationProcessor('org.openjdk.jmh:jmh-generator-annprocess:1.37')

    implementation(core)
    implementation(platform('io.micronaut.serde:micronaut-serde-bom:3.2.6'))
    implementation('io.micronaut.graphql:micronaut-graphql:5.1.0')
    implementation('io.micronaut:micronaut-http-server-netty')
    implementation('io.micronaut:micronaut-http-client')
    implementation('io.micronaut.serde:micronaut-serde-jackson')
    implementation('org.openjdk.jmh:jmh-core:1.37')
}

tasks.register('jmh', JavaExec) {
    classpath = sourceSets.main.runtimeClasspath
    mainClass = 'org.openjdk.jmh.Main'
    args 'HttpEndToEnd', '-p', 'api=ping', '-f', '5', '-prof', 'gc'
}
```

1. Copy `HttpEndToEndBenchmark.java` and `PingGraphQLFactory.java` into its
   `src/main/java/io/micronaut/graphql/benchmarks/`. The two files refer to no other class of this
   module, only to each other.
2. Run `./gradlew jmh` there. Then run
   `java -jar benchmarks/build/libs/benchmarks-*-jmh.jar HttpEndToEnd -p api=ping -f 5 -prof gc`
   here, with the same JDK, on the same quiet machine.

Two differences remain:

- GraphQL Java differs: 5.1.0 uses 26.0 and 6.0 uses 26.2, so part of any difference belongs to
  GraphQL Java.
- The 5.x project runs from its classpath, while this module runs from a fat jar. That affects
  class loading at startup, not the steady-state throughput that the benchmark measures.
