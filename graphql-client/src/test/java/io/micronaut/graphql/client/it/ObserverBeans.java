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
package io.micronaut.graphql.client.it;

import io.micronaut.context.BeanProvider;
import io.micronaut.context.annotation.Requires;
import io.micronaut.core.annotation.Order;
import io.micronaut.graphql.client.GraphQLClientObserver;
import io.micronaut.graphql.client.GraphQLResponseError;
import jakarta.inject.Singleton;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Collectors;

/**
 * The observers of {@code GraphQLClientObserverSpec}: two that throw, ahead of one that records.
 */
final class ObserverBeans {

    private ObserverBeans() {
    }

    @Singleton
    @Order(1)
    @Requires(property = "spec.name", value = "GraphQLClientObserverSpec")
    static class FailingToStart implements GraphQLClientObserver {

        @Override
        public Observation start(Call call) {
            throw new IllegalStateException("start");
        }
    }

    @Singleton
    @Order(2)
    @Requires(property = "spec.name", value = "GraphQLClientObserverSpec")
    static class Failing implements GraphQLClientObserver {

        @Override
        public Observation start(Call call) {
            return new Observation() {
                @Override
                public void errors(List<GraphQLResponseError> errors) {
                    throw new StackOverflowError("errors");
                }

                @Override
                public void end(Outcome outcome, Throwable failure) {
                    throw new StackOverflowError("end");
                }
            };
        }
    }

    /**
     * Calls no client itself, but can get one.
     */
    @Singleton
    @Requires(property = "observer.client", value = "provider")
    static class Reaching implements GraphQLClientObserver {

        private final BeanProvider<LibraryClient> client;
        volatile LibraryClient reached;

        Reaching(BeanProvider<LibraryClient> client) {
            this.client = client;
        }

        @Override
        public Observation start(Call call) {
            reached = client.get();
            return (outcome, failure) -> { };
        }
    }

    /**
     * Records each call as its number, type and name, and what it is told of it.
     */
    @Singleton
    @Order(3)
    @Requires(property = "spec.name", value = "GraphQLClientObserverSpec")
    static class Recording implements GraphQLClientObserver {

        final List<Call> calls = new CopyOnWriteArrayList<>();
        final List<String> log = new CopyOnWriteArrayList<>();

        @Override
        public Observation start(Call call) {
            calls.add(call);
            int number = calls.size();
            log.add(number + " start");
            return new Observation() {
                @Override
                public void errors(List<GraphQLResponseError> errors) {
                    log.add(number + " errors " + errors.stream().map(GraphQLResponseError::message).collect(Collectors.joining(",")));
                }

                @Override
                public void end(Outcome outcome, Throwable failure) {
                    log.add(number + " " + outcome + (failure == null ? "" : " " + failure.getClass().getSimpleName()));
                }
            };
        }

        void clear() {
            calls.clear();
            log.clear();
        }
    }
}
