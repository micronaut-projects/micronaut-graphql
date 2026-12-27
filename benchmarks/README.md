# Micronaut GraphQL benchmarks

JMH benchmarks of Micronaut GraphQL 6. Each one answers a question that a user or a maintainer
of 6.0 has. The module is not published, and Sonar skips it. `check` compiles the benchmarks, the
classes that JMH generates for them, the startup application and its harness, without running a
benchmark. The 5.x build in `benchmarks/v5` is not part of the repository's build.

CI runs the [allocation check](#the-allocation-check), which fails when a benchmark allocates more
than its recorded baseline. [What has been recorded](#what-has-been-recorded) has the timings of
6.0, and of 5.x to compare with.

## Layout

| Directory | Gradle project | Contents |
|---|---|---|
| `benchmarks/` | `:benchmarks` | The JMH benchmarks, in `src/jmh/java`, and in `src/portable/java` the classes that use no Micronaut GraphQL type, so that `benchmarks/v5` compiles them against 5.x: `HttpEndToEndBenchmark`, its `GraphQL` bean `PortableGraphQLFactory`, and `Queries`, the documents and their expected data. `src/allocation/java` compares the results of the [allocation check](#the-allocation-check) with `allocation-baseline.txt`. |
| `benchmarks/schema-first/` | `:benchmarks-schema-first` | The API schema first: the SDL in `src/main/resources/graphql/library.graphqls`, the annotated `LibraryApi`, and `HandWrittenWiring`, which wires the same SDL with `DataFetcher`s and `DataLoader`s. |
| `benchmarks/code-first/` | `:benchmarks-code-first` | The same API code first. The annotation processor generates `META-INF/micronaut/graphql/generated/codefirst/schema.graphqls`, which is the same schema as `library.graphqls`. |
| `benchmarks/app/` | `:benchmarks-app` | The application of the startup harness, which runs on the JVM or as a native image, and the harness, `StartupHarness`, in `src/harness/java`. See [Startup and memory](#startup-and-memory). |
| `benchmarks/v5/` | none: a build of its own | The HTTP benchmark on Micronaut GraphQL 5.x: `src/portable/java` compiled against the published 5.x artifacts. See [Comparing with 5.x](#comparing-with-5x). |
| `benchmarks/scripts/` | | `record.sh`, which runs a part of the suite and records its results. See [Recording results](#recording-results). |
| `benchmarks/results/` | | Recorded results, as JSON, and in `reference/` the numbers of other frameworks. |

The two styles have to be separate modules, because the annotation processor decides between
schema first and code first for each module, by whether it has SDL files. Each benchmark starts an
application context with one API, chosen by `benchmark.api`. The modules are compiled with the ids
`schemafirst` and `codefirst` (the `micronaut.graphql.module` processor option), and the class
loader of each context hides the class that the processor generated for the other module, so the
context builds the schema of its own module from its generated class, without parsing SDL, as an
application with one module does. The startup application instead sets `graphql.schema.locations`
to its API's SDL, which it parses: a native image finds its services at build time, so it cannot
hide one.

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
| `HttpEndToEndBenchmark` | What throughput and what latency does an application have over HTTP, for the trivial query, the 100-item list, N+1 (100 authors and their books) with and without batching, and the 5 KB document? It sends `POST /graphql` through the embedded Netty server with the Micronaut HTTP client, over loopback. `throughput` reports operations per second. `latency` uses JMH's `SampleTime` mode, which times a sample of the requests, not every one, and reports the percentiles of the sampled latencies: p50, p90, p95, p99, p99.9, p99.99 and p100, which is the slowest sampled request, as a slower one may not be sampled. `@Setup` checks the data of the first response, and every request then checks that its body is the same. **Noisy**: see below. | `query`: `trivial`, `list`, `batched`, `naive` (N+1 without batching: the same data as `batched`, from one backend call for each author), `large`. `api`: `schema-first` (the annotated API with the default configuration, which runs blocking resolver methods on the blocking executor), `schema-first-inline` (the same with `graphql.schema.offload-blocking: false`, so that they run on the event loop), `graphql-bean` (`PortableGraphQLFactory`, a `GraphQL` bean of the application's own with `DataFetcher`s and a `DataLoaderRegistry` bean, which also runs on 5.x). `accept`: `application/graphql-response+json`; pass `-p accept=application/json` for the other |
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

To record results as JSON in `benchmarks/results/`, use `benchmarks/scripts/record.sh`: see
[Recording results](#recording-results).

These Gradle properties override the annotations: `jmh.includes`, `jmh.excludes`, `jmh.fork`,
`jmh.warmupIterations`, `jmh.iterations`, `jmh.warmup`, `jmh.timeOnIteration`, `jmh.threads`,
`jmh.benchmarkMode`, `jmh.profilers`, `jmh.jvmArgsAppend` and `jmh.resultFormat`. Results go to
`benchmarks/build/results/jmh/`.

The benchmark jar takes JMH's own options, which is quicker when you run benchmarks again:

```
./gradlew :benchmarks:jmhJar
java -jar benchmarks/build/libs/benchmarks-jmh.jar ExecutorOverhead -prof gc -f 5 -wi 5 -i 10
java -jar benchmarks/build/libs/benchmarks-jmh.jar StartupBenchmark -f 30
java -jar benchmarks/build/libs/benchmarks-jmh.jar HttpEndToEnd -t 4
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

## The allocation check

`checkAllocation` runs the benchmarks for a short time with JMH's `gc` profiler and compares the
bytes that each allocates per operation with `allocation-baseline.txt`:

```
./gradlew :benchmarks:checkAllocation
```

It fails, naming the benchmark, its baseline, the measured value and the difference, when a
benchmark

- allocates more than 2% above its baseline;
- is not in the baseline, so that a new benchmark needs one;
- is in the baseline, but was not measured, because it was removed or renamed.

A benchmark that allocates over 2% less than its baseline is reported without failing: lower the
baseline, so that the check keeps the improvement. The task takes about 7 minutes, and
`.github/workflows/benchmarks.yml` runs it on pull requests that change the code the benchmarks
measure and are not drafts, on pushes to the release branches, and by hand.

### What it does not check

- **Time.** It says nothing about throughput, latency or startup time. Those numbers move too much
  on a shared runner to fail a build: measure them on a quiet machine, see [Recording
  results](#recording-results).
- **What the optimizing compiler removes.** It runs with the C1 compiler only
  (`-XX:TieredStopAtLevel=1`). C2 and Graal remove allocations of code that they inline, and what
  they inline differs from run to run: two runs of the same code with C2 differed by 4% for the
  median benchmark, and by 26% for one. C1 removes none, so the numbers are the bytes that the code
  asks for. They are higher than what an application allocates once it is warm, and a change that
  only makes C2 remove less is not noticed.

These are left out, with `allocationExcludes` and `allocationParameters` in `build.gradle`:

- `HttpEndToEndBenchmark` with `api=schema-first`, whose resolver methods run on the blocking
  executor: with the large query, what it allocates moved by 1.3% between three runs, too close to
  the tolerance. The other two values of `api` cover the controller, JSON and Netty, and
  `ResolverBindingBenchmark` covers the blocking executor.
- `HttpEndToEndBenchmark.latency`, which sends the same requests as `throughput`.
- `NPlusOneBenchmark` with `callCost=10000`: the simulated cost of a backend call is CPU time, which
  allocates nothing.

Every other benchmark is measured. `StartupBenchmark` then runs its iterations in one JVM, so it
checks what a context start and the first query allocate in a warm JVM, not in a cold one.

### Why 2%

The value of a benchmark is the median of its five iterations rather than JMH's score, which is the
mean. What other threads allocate meanwhile counts too, and JMH itself allocates at the end of a
fork, so the last iteration is nearly always the highest, sometimes several times the others: the
mean of one benchmark moved by over 80% between runs.

The tolerance is twice the largest difference between runs of the same code. They ran on one
machine, which was heavily loaded, on Temurin 25.0.4 and GraalVM 25.0.5, 9 to 13 times for each
benchmark. The median benchmark differed by 0.05%, and all but two by less than 0.5%:
`HttpEndToEndBenchmark` with the trivial query by 1.0%, and
`ExecutorOverheadBenchmark.executorWithPolicies` with the failing one by 0.7%. So a change that
allocates up to 2% more passes, which is about 220 bytes for the trivial query in process, and
120 KB for a context start.

The operating system and the path of the checkout change what a context start and building the
schema allocate: on Linux, `StartupBenchmark` and `SchemaStyleBenchmark.buildGraphQL` allocated up
to 0.6% less than on macOS, where the baseline was recorded. The benchmarks run without environment
variables, as Micronaut reads each one when a context starts: with those of each machine,
`StartupBenchmark` differed by over 3% between two machines.

### Updating the baseline

A change that allocates more on purpose, or a new version of a dependency, needs a new baseline:

```
./gradlew :benchmarks:updateAllocationBaseline
```

It measures again and writes `allocation-baseline.txt`. Read the diff: only the benchmarks that the
change affects should move by more than a few bytes in a thousand. Commit it with the change, and
say in the commit why it allocates more. To write what `checkAllocation` has just measured, rather
than measure again, add `-x :benchmarks:measureAllocation`.

To leave a benchmark out, because what it allocates is not stable, add it to `allocationExcludes` in
`build.gradle`, and to the list above with the reason. Another major version of the JDK needs a new
baseline too, as its classes and the size of its objects may differ.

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

`benchmarks/scripts/record.sh startup-jvm <label>` and `startup-native <label>` run these commands
and record the results: see [Recording results](#recording-results).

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
  compiles, and the runtime then builds it from the generated class like a written one. So the build time that the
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
  `batched` and `naive` cases check the data, but not the number of backend calls, which only the
  in-process `NPlusOneBenchmark` can count.

## What has been recorded

- **The allocation baseline**, `allocation-baseline.txt`: see [The allocation
  check](#the-allocation-check).
- **A timing baseline** of 27 December 2026: throughput, latency, startup time and memory of 6.0,
  and the HTTP cases on 5.1.0. [`results/2026-12-27-baseline.md`](results/2026-12-27-baseline.md)
  has the numbers in tables, what they show, and how they were measured.

These have not been recorded yet:

- **Targets.** None have been set. Choose them from the timing baseline, and write them here.
- **Numbers before and after the performance changes of 6.0.** None are recorded here. To measure
  one of them, revert it on a branch, so that the benchmarks stay the same, and run
  `record.sh suite before` there and `record.sh suite after` without the revert, on the same
  machine and JDK.
- **Spring for GraphQL and Quarkus.** There are no numbers of either. See
  [Reference numbers](#reference-numbers-spring-for-graphql-and-quarkus) for how to add them.

## Recording results

`benchmarks/scripts/record.sh` runs a part of the suite and writes its results as JSON to
`benchmarks/results/<yyyy-mm-dd>-<label>-<part>.json`, with the commit, the OS, the processors
and the JDK of the run in `<...>.env.json` next to it, which it writes with `jq`, so `jq` must be
on the `PATH`:

```
benchmarks/scripts/record.sh suite baseline            # every JMH benchmark, with its annotations' settings
benchmarks/scripts/record.sh http baseline             # the HTTP cases: throughput and latency percentiles
benchmarks/scripts/record.sh compare-5x baseline       # the HTTP cases on 6.0 and on 5.x: see below
benchmarks/scripts/record.sh startup-jvm baseline      # the startup harness on the JVM
benchmarks/scripts/record.sh startup-native baseline   # the startup harness on a native image
```

The JMH parts write JMH's own JSON (`-rf json`), whose `primaryMetric` has the score, its error
and, for `latency`, the percentiles in `scorePercentiles`. Options after the label go to JMH, such as
`-f 5 -prof gc` or `-p query=list`, or to the startup harness, such as `--runs 30 --api code-first`.
`RESULTS_DIR` writes elsewhere, and `SMOKE=1` proves that a part runs, with 1 fork and 1 short
iteration, or 2 startup runs: its numbers mean nothing, so give it a `RESULTS_DIR` of its own.

A baseline is the five parts with the same label, run one after another on a quiet machine, with
the same JDK. Commit the files of a baseline that the team should compare against. The machine and
the JDK matter more than the commit: compare only results of the same machine and JDK.

## Comparing with 5.x

Most of the suite measures what only 6.0 has. 5.x has no `GraphQLExecutor`, no annotated
resolvers, no `@Batched`, no code-first schemas and no document cache, and the in-process
benchmarks are written against the 6.0 API, under the 6.0 package `io.micronaut.graphql`.

What both versions have is an application's own `GraphQL` bean served over HTTP, with a
`DataLoaderRegistry` bean for each request. That is the `graphql-bean` case of
`HttpEndToEndBenchmark`: `PortableGraphQLFactory` wires the schema of `library.graphqls` with
`DataFetcher`s and data loaders, and the classes of `src/portable/java` use only Micronaut, GraphQL
Java and JMH. So all the HTTP cases run on both versions.

`benchmarks/v5/` is a build of its own, outside the repository's build, which compiles
`src/portable/java` and the SDL against the published Micronaut GraphQL 5.x artifacts. Its
`gradle.properties` sets the 5.x release (`micronautGraphqlVersion`, 5.1.0), and its
`settings.gradle` imports this repository's version catalog for the Micronaut core, serde and JMH
versions, so that only Micronaut GraphQL and GraphQL Java differ. `record.sh compare-5x` runs the cases on both versions, with the same JMH options:

```
benchmarks/scripts/record.sh compare-5x baseline       # writes <...>-compare-5x-6.0.json and <...>-compare-5x-5.x.json
./gradlew -p benchmarks/v5 jmh                         # the 5.x side alone
./gradlew -p benchmarks/v5 jmh -Pjmh.args="HttpEndToEnd -p api=graphql-bean -p query=list -f 5"
```

Both sides use `accept=application/json`, which both versions answer with `application/json`.
Two differences remain:

- GraphQL Java differs: 5.1.0 uses 26.0 and 6.0 uses 26.2, so part of any difference belongs to
  GraphQL Java.
- The 5.x side runs from its classpath, while the 6.0 side runs from the fat benchmark jar. That
  affects class loading, not the steady state that the benchmark measures.

The startup harness doesn't run on 5.x: its application uses the 6.0 annotated API.

## Reference numbers: Spring for GraphQL and Quarkus

`benchmarks/results/reference/` holds numbers of other frameworks for the same cases, to put the
6.0 numbers in context: one file for each framework and version, in the format of
`TEMPLATE.json`, with how the numbers were obtained in `source`. There are none yet. Numbers of
another machine or JDK are an order of magnitude, not a comparison: to compare, run the other
framework's application with the same HTTP cases on the same machine, and record it there.
