/*
 * Copyright 2017-2026 original authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.micronaut.graphql

import graphql.ErrorClassification
import graphql.ExecutionResult
import graphql.GraphQLError
import graphql.execution.AbortExecutionException
import graphql.language.SourceLocation
import io.micronaut.core.convert.ConversionService
import io.micronaut.core.io.ResourceResolver
import io.micronaut.core.io.buffer.ReadBufferFactory
import io.micronaut.core.io.file.TemporaryFileResource
import io.micronaut.http.HttpRequest
import io.micronaut.http.HttpStatus
import io.micronaut.http.MediaType
import io.micronaut.http.multipart.CompletedAttribute
import io.micronaut.http.multipart.CompletedFileUpload
import io.micronaut.http.multipart.CompletedPart
import io.micronaut.http.multipart.FormFieldMetadata
import io.micronaut.http.server.multipart.MultipartBody
import io.micronaut.json.JsonMapper
import org.reactivestreams.Subscriber
import org.reactivestreams.Subscription
import reactor.core.publisher.Flux
import reactor.core.scheduler.Schedulers
import spock.lang.Specification
import spock.lang.TempDir

import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit

class Phase1RemediationSpec extends Specification {

    @TempDir
    Path directory

    void "multipart collectParts enforces maxParts"() {
        given:
        def parts = (1..3).collect { i ->
            CompletedAttribute.create(
                    new FormFieldMetadata("p$i", null, MediaType.TEXT_PLAIN_TYPE),
                    ReadBufferFactory.getJdkFactory().adapt("v$i".getBytes(StandardCharsets.UTF_8))
            )
        }
        MultipartBody body = { Subscriber<? super CompletedPart> sub ->
            Flux.fromIterable(parts).subscribe(sub)
        } as MultipartBody

        when:
        GraphQLMultipartParser.collectParts(body, 2, Runnable::run).get(2, TimeUnit.SECONDS)

        then:
        ExecutionException e = thrown()
        e.cause instanceof GraphQLRequestException
        ((GraphQLRequestException) e.cause).status == HttpStatus.BAD_REQUEST
        e.cause.message.contains("more than 2 parts")
    }

    void "the parts of a request that is #end are released on the executor, not on the thread that delivers or cancels them"() {
        given: "parts whose files are deleted, which blocks"
        def files = (1..3).collect { Files.writeString(directory.resolve("part" + it), "x") }
        def parts = files.withIndex().collect { file, i ->
            CompletedFileUpload.ofFile(new FormFieldMetadata("p" + i, "p" + i, MediaType.TEXT_PLAIN_TYPE),
                    new TemporaryFileResource(file), 1)
        }
        List<Runnable> deferred = []
        Subscriber<CompletedPart> source = null
        MultipartBody body = { Subscriber<? super CompletedPart> sub ->
            source = sub
            sub.onSubscribe(Stub(Subscription))
        } as MultipartBody

        when:
        def collected = GraphQLMultipartParser.collectParts(body, 2, deferred::add)
        source.onNext(parts[0])
        source.onNext(parts[1])
        if (end == "cancelled") {
            collected.cancel(true)
        }
        source.onNext(parts[2])

        then:
        collected.isDone()
        files.every { Files.exists(it) }

        when:
        deferred*.run()

        then: "the one that arrived last too"
        files.every { !Files.exists(it) }

        where:
        end << ["rejected", "cancelled"]
    }

    void "a part that the executor refuses to release is left to the server, and the request has its own error"() {
        given: "files that arrive on a thread that must not block"
        def files = (1..3).collect { Files.writeString(directory.resolve("refused" + it), "x") }
        def parts = files.withIndex().collect { file, i ->
            CompletedFileUpload.ofFile(new FormFieldMetadata("p" + i, "p" + i, MediaType.TEXT_PLAIN_TYPE),
                    new TemporaryFileResource(file), 1)
        }
        MultipartBody body = { Subscriber<? super CompletedPart> sub ->
            Flux.fromIterable(parts).publishOn(Schedulers.parallel()).subscribe(sub)
        } as MultipartBody

        when:
        GraphQLMultipartParser.collectParts(body, 2, { throw new RejectedExecutionException() } as Executor).get(2, TimeUnit.SECONDS)

        then:
        ExecutionException e = thrown()
        e.cause instanceof GraphQLRequestException
        e.cause.message.contains("more than 2 parts")

        when: "the request ends, which closes them"
        parts*.close()

        then:
        files.every { !Files.exists(it) }
    }

    void "empty application/graphql body is rejected with 422"() {
        given:
        def executor = Executors.newSingleThreadExecutor()
        def httpConfig = new GraphQLHttpConfiguration()
        httpConfig.legacyContentTypes = true
        def controller = new GraphQLController(
                { GraphQLRequest req -> CompletableFuture.completedFuture(ExecutionResult.newExecutionResult().build()) } as GraphQLExecutor,
                new JacksonGraphQLJsonSerializer(JsonMapper.createDefault()),
                httpConfig,
                new GraphQLExecutionConfiguration(),
                executor)

        when:
        def response = controller.post(null, null, null, null,
                HttpRequest.POST("/graphql", "   ".getBytes(StandardCharsets.UTF_8))
                        .contentType(MediaType.APPLICATION_GRAPHQL_TYPE))
                .toCompletableFuture().get(2, TimeUnit.SECONDS)

        then:
        response.status() == HttpStatus.UNPROCESSABLE_ENTITY

        cleanup:
        executor.shutdownNow()
    }

    void "GraphQLErrorMapper.failed normalizes null message and error type"() {
        given:
        def mapper = new GraphQLErrorMapper(List.of(), null, List.of(),
                new GraphQLExecutionConfiguration.ErrorsConfiguration(), null)
        def error = new NullMessageError()

        when:
        def result = mapper.failed(error)

        then:
        result.errors.size() == 1
        result.errors[0].message != null
        result.errors[0].errorType != null
    }

    void "GraphQLErrorMapper.failed normalizes the errors of an aborted execution too"() {
        given:
        def mapper = new GraphQLErrorMapper(List.of(), null, List.of(),
                new GraphQLExecutionConfiguration.ErrorsConfiguration(), null)

        when:
        def result = mapper.failed(new AbortExecutionException([new NullMessageError()]))

        then:
        result.errors.size() == 1
        result.errors[0].message != null
        result.errors[0].errorType != null
    }

    void "GraphQLErrorMapper.failed leaves alone the errors of an aborted execution that it drops"() {
        given:
        def mapper = new GraphQLErrorMapper(List.of(), null, List.of(),
                new GraphQLExecutionConfiguration.ErrorsConfiguration(), 1)
        def dropped = Mock(GraphQLError)

        when:
        def result = mapper.failed(new AbortExecutionException([new NullMessageError(), dropped, dropped]))

        then:
        0 * dropped._
        result.errors.size() == 2
        result.errors[0].message != null
        result.errors[1].errorType == GraphQLErrorType.TOO_MANY_ERRORS
        result.errors[1].extensions == [droppedErrors: 2]
    }

    void "GraphiQL template-parameters cannot override built-in parameters"() {
        given:
        def config = new GraphQLConfiguration()
        config.graphiql.pageTitle = "Safe <Title>"
        config.graphiql.templateParameters = [pageTitle: "<script>alert(1)</script>"]
        def controller = new GraphiQLController(config, null, new ResourceResolver(), ConversionService.SHARED)

        when:
        String page = controller.get()

        then:
        page.contains("Safe &lt;Title&gt;")
        !page.contains("<script>alert(1)</script>")
    }

    static class NullMessageError extends RuntimeException implements GraphQLError {
        @Override
        String getMessage() {
            return null
        }

        @Override
        List<SourceLocation> getLocations() {
            return List.of()
        }

        @Override
        ErrorClassification getErrorType() {
            return null
        }
    }
}
