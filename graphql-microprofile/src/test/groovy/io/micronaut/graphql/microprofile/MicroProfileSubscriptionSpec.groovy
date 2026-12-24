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
package io.micronaut.graphql.microprofile

import graphql.ExecutionResult
import io.micronaut.context.ApplicationContext
import io.micronaut.graphql.GraphQLExecutor
import io.micronaut.graphql.GraphQLRequest
import org.reactivestreams.Publisher
import reactor.core.publisher.Flux

import java.nio.file.Path

class MicroProfileSubscriptionSpec extends CompilingSpec {

    void "the @Subscription of #annotation makes a method a subscription, named as a query is"() {
        given:
        Path api = compile("test.Api", """
            package test;

            import java.util.concurrent.Flow;
            import org.eclipse.microprofile.graphql.GraphQLApi;
            import org.eclipse.microprofile.graphql.Name;
            import org.eclipse.microprofile.graphql.Query;
            import org.reactivestreams.FlowAdapters;
            import org.reactivestreams.Publisher;
            import reactor.core.publisher.Flux;

            @GraphQLApi
            public class Api {

                @Query
                public String hello() { return "Hello"; }

                @$annotation
                public Publisher<Integer> getCountdown(int from) { return Flux.range(1, from).map(i -> from + 1 - i); }

                @$annotation("ticks")
                public Flow.Publisher<String> other() { return FlowAdapters.toFlowPublisher(Flux.just("tick", "tock")); }

                @$annotation
                @Name("alarm")
                public Publisher<String> another() { return Flux.just("ring"); }
            }
            """)
        ApplicationContext context = start([:], api)

        expect:
        events(context, "countdown(from: 3)") == [[countdown: 3], [countdown: 2], [countdown: 1]]
        events(context, "ticks") == [[ticks: "tick"], [ticks: "tock"]]
        events(context, "alarm") == [[alarm: "ring"]]

        cleanup:
        context.close()

        where:
        annotation << ["org.eclipse.microprofile.graphql.Subscription", "io.smallrye.graphql.api.Subscription"]
    }

    void "a source that fails with a checked exception shows its message, as a query does"() {
        given:
        Path api = compile("test.Api", """
            package test;

            import org.eclipse.microprofile.graphql.GraphQLApi;
            import org.eclipse.microprofile.graphql.Query;
            import org.eclipse.microprofile.graphql.Subscription;
            import org.reactivestreams.Publisher;
            import reactor.core.publisher.Flux;

            @GraphQLApi
            public class Api {

                @Query
                public String hello() { return "Hello"; }

                @Subscription
                public Publisher<Integer> checked() { return Flux.error(new Exception("No such hero")); }

                @Subscription
                public Publisher<Integer> unchecked() { return Flux.error(new IllegalStateException("internal detail")); }
            }
            """)
        ApplicationContext context = start([:], api)

        expect:
        failure(context, "checked") == ["No such hero"]
        failure(context, "unchecked") == ["Server Error"]

        cleanup:
        context.close()
    }

    private static List<String> failure(ApplicationContext context, String field) {
        ExecutionResult result = context.getBean(GraphQLExecutor)
            .execute(GraphQLRequest.builder("subscription { $field }").build()).toCompletableFuture().get()
        return Flux.from(result.<Publisher<ExecutionResult>> getData()).blockLast().errors*.message
    }

    private static List<Object> events(ApplicationContext context, String field) {
        ExecutionResult result = context.getBean(GraphQLExecutor)
            .execute(GraphQLRequest.builder("subscription { $field }").build()).toCompletableFuture().get()
        assert result.errors.isEmpty()
        return Flux.from(result.<Publisher<ExecutionResult>> getData()).map { it.getData() }.collectList().block()
    }
}
