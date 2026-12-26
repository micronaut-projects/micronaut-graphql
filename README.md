# Micronaut GraphQL

[![Maven Central](https://img.shields.io/maven-central/v/io.micronaut.graphql/micronaut-graphql.svg?label=Maven%20Central)](https://search.maven.org/search?q=g:%22io.micronaut.graphql%22%20AND%20a:%22micronaut-graphql%22)
[![Build Status](https://github.com/micronaut-projects/micronaut-graphql/workflows/Java%20CI/badge.svg)](https://github.com/micronaut-projects/micronaut-graphql/actions)
[![Revved up by Develocity](https://img.shields.io/badge/Revved%20up%20by-Develocity-06A0CE?logo=Gradle&labelColor=02303A)](https://develocity.micronaut.io/scans)

Integration between [Micronaut](https://micronaut.io) and [GraphQL Java](https://www.graphql-java.com/) with compile-time annotation processing, zero-reflection GraalVM native image support, MicroProfile GraphQL compatibility, a `GraphQLTester` for in-process and HTTP tests, and GraphQL over HTTP / WebSockets / SSE transports.

## Features

* **Compile-time Annotated Resolvers & Code-First Schemas**: Bind SDL schemas to annotated bean methods at compile time, or generate GraphQL schemas directly from Java, Kotlin, Groovy, or Python types.
* **GraphQL over HTTP, SSE & `graphql-transport-ws`**: Spec-compliant HTTP transport, Server-Sent Events, GraphQL multipart uploads, persisted queries / APQ, and WebSocket subscriptions.
* **Incremental Delivery**: opt-in `@defer` over HTTP (`multipart/mixed` or Server-Sent Events) and WebSocket.
* **Declarative Client**: `@GraphQLClient` interfaces that call other GraphQL services, validated against their schema at compile time.
* **Build Plugins**: Gradle and Maven plugins that validate schemas and operations, find breaking schema changes and generate client records.
* **Security & Resilience**: Default depth/complexity limits, execution timeouts, introspection controls, error masking, and security rule enforcement.
* **Observability**: Automatic Micrometer metrics and OpenTelemetry tracing.

## Documentation

* [Release Documentation](https://micronaut-projects.github.io/micronaut-graphql/latest/guide/)
* [Snapshot Documentation](https://micronaut-projects.github.io/micronaut-graphql/snapshot/guide/)

## Examples

The examples of the guide, in Java, Kotlin, Groovy, and Python, live under [`docs-examples/`](docs-examples), and runnable Java applications under [`examples/`](examples).

## Snapshots and Releases

Snapshots are published automatically to Sonatype Snapshots via [GitHub Actions](https://github.com/micronaut-projects/micronaut-graphql/actions). See the [Micronaut Docs](https://docs.micronaut.io/latest/guide/index.html#usingsnapshots) for snapshot configuration. Releases are automated via [GitHub Releases](https://github.com/micronaut-projects/micronaut-graphql/releases).
