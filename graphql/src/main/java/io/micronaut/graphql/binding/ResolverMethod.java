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
package io.micronaut.graphql.binding;

import io.micronaut.core.annotation.NonBlocking;
import io.micronaut.core.propagation.PropagatedContext;
import io.micronaut.core.type.ReturnType;
import io.micronaut.core.util.KotlinUtils;
import io.micronaut.inject.ExecutableMethod;
import org.jspecify.annotations.Nullable;
import org.reactivestreams.FlowAdapters;
import io.micronaut.core.async.publisher.Publishers;
import org.reactivestreams.Publisher;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executor;
import java.util.concurrent.Flow;
import java.util.function.Supplier;

/**
 * A resolver method of a {@code @GraphQLApi} bean, and how its results are adapted for
 * GraphQL Java.
 *
 * @since 6.0.0
 */
final class ResolverMethod {

    private static final ClassValue<Boolean> KOTLIN_FLOWS = new ClassValue<>() {
        @Override
        protected Boolean computeValue(Class<?> type) {
            return KotlinUtils.KOTLIN_COROUTINES_SUPPORTED && KotlinSupport.isFlow(type);
        }
    };

    private final ExecutableMethod<Object, Object> method;
    private final Supplier<Object> bean;
    private final @Nullable Executor executor;

    /**
     * @param method   the method
     * @param bean     the bean the method is invoked on
     * @param executor the executor a blocking method runs on, or {@code null} to run it on the
     *                 calling thread
     */
    ResolverMethod(ExecutableMethod<Object, Object> method, Supplier<Object> bean, @Nullable Executor executor) {
        this.method = method;
        this.bean = bean;
        this.executor = executor;
    }

    ExecutableMethod<Object, Object> method() {
        return method;
    }

    /**
     * @return whether the method's declared result gives one value later, such as a
     * {@link CompletionStage} or a {@code Mono}, rather than a stream of values
     */
    boolean singleValued() {
        Class<?> type = method.getReturnType().getType();
        return CompletionStage.class.isAssignableFrom(type) || Publishers.isSingle(type);
    }

    /**
     * @param method the method
     * @return whether the method blocks the thread that calls it
     */
    static boolean blocks(ExecutableMethod<?, ?> method) {
        ReturnType<?> returnType = method.getReturnType();
        return !(returnType.isAsync()
                || returnType.isReactive()
                || Flow.Publisher.class.isAssignableFrom(returnType.getType())
                || method.isSuspend()
                || method.hasAnnotation(NonBlocking.class));
    }

    /**
     * Invokes the method, on the executor when it blocks.
     *
     * @param arguments the arguments
     * @param adapter   adapts a result that is neither {@code null} nor a {@link CompletionStage}
     * @return the result, or a {@link CompletionStage} of it
     */
    @Nullable Object invoke(Object[] arguments, ResultAdapter adapter) {
        if (executor == null) {
            return adapter.adapt(call(arguments));
        }
        CompletableFuture<Object> future = new CompletableFuture<>();
        executor.execute(PropagatedContext.wrapCurrent(() -> {
            try {
                Object result = adapter.adapt(call(arguments));
                if (result instanceof CompletionStage<?> stage) {
                    stage.whenComplete((value, error) -> complete(future, value, error));
                } else {
                    future.complete(result);
                }
            } catch (Throwable e) {
                future.completeExceptionally(e);
            }
        }));
        return future;
    }

    private @Nullable Object call(Object[] arguments) {
        if (method.isSuspend()) {
            return KotlinSupport.invokeSuspend(continuation -> {
                arguments[arguments.length - 1] = continuation;
                return method.invoke(bean.get(), arguments);
            });
        }
        return method.invoke(bean.get(), arguments);
    }

    private static void complete(CompletableFuture<Object> future, @Nullable Object value, @Nullable Throwable error) {
        if (error == null) {
            future.complete(value);
        } else {
            future.completeExceptionally(error);
        }
    }

    /**
     * Adapts the result of a resolver method.
     */
    @FunctionalInterface
    interface ResultAdapter {

        /**
         * @param result the result
         * @return the adapted result
         */
        @Nullable Object adapt(@Nullable Object result);

        /**
         * @param list         whether the field is a list
         * @param singleValued whether the method declares a result that gives one value, such as
         *                     a {@code Mono}, rather than a stream of values
         * @return the adapter of a field: optionals are unwrapped and a reactive result
         * becomes a {@link CompletionStage} of its value; a stream is collected for a list field
         */
        static ResultAdapter field(boolean list, boolean singleValued) {
            boolean collect = list && !singleValued;
            return result -> {
                if (result instanceof Optional<?> optional) {
                    return optional.orElse(null);
                }
                Publisher<?> publisher = publisher(result);
                if (publisher != null) {
                    return collect ? Flux.from(publisher).collectList().toFuture() : Mono.from(publisher).toFuture();
                }
                return result;
            };
        }

        /**
         * @return the adapter of a subscription field, which must give a publisher
         */
        static ResultAdapter subscription() {
            return result -> {
                Publisher<?> publisher = publisher(result);
                if (publisher == null && result != null) {
                    throw new IllegalStateException("A subscription method must return a Publisher, not " + result.getClass().getName());
                }
                return publisher;
            };
        }

        /**
         * @param singleValued whether the method declares a result that gives one value, such as
         *                     a {@code Mono} of the whole batch, rather than a stream of the
         *                     value of each object
         * @return the adapter of a batch method, which gives a map or a list of values
         */
        static ResultAdapter batch(boolean singleValued) {
            return result -> {
                Publisher<?> publisher = publisher(result);
                if (publisher == null) {
                    return result;
                }
                return singleValued ? Mono.from(publisher).toFuture() : Flux.from(publisher).collectList().toFuture();
            };
        }

        private static @Nullable Publisher<?> publisher(@Nullable Object result) {
            if (result instanceof Publisher<?> publisher) {
                return publisher;
            }
            if (result instanceof Flow.Publisher<?> publisher) {
                return FlowAdapters.toPublisher(publisher);
            }
            if (result != null && KOTLIN_FLOWS.get(result.getClass())) {
                return KotlinSupport.publisher(result);
            }
            return null;
        }
    }
}
