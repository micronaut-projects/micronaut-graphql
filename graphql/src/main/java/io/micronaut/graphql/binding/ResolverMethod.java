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
import io.micronaut.core.async.publisher.Publishers;
import io.micronaut.core.convert.ConversionService;
import io.micronaut.core.propagation.PropagatedContext;
import io.micronaut.core.type.Argument;
import io.micronaut.core.type.ReturnType;
import io.micronaut.core.util.KotlinUtils;
import io.micronaut.graphql.FieldFetch;
import io.micronaut.graphql.OperationPropagatedContext;
import io.micronaut.inject.ExecutableMethod;
import org.jspecify.annotations.Nullable;
import org.reactivestreams.FlowAdapters;
import org.reactivestreams.Publisher;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.Optional;
import java.util.OptionalDouble;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executor;
import java.util.concurrent.Flow;
import java.util.concurrent.FutureTask;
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

    private static final ClassValue<Boolean> KOTLIN_DEFERRED = new ClassValue<>() {
        @Override
        protected Boolean computeValue(Class<?> type) {
            return KotlinUtils.KOTLIN_COROUTINES_SUPPORTED && KotlinSupport.isDeferred(type);
        }
    };

    private final ExecutableMethod<Object, Object> method;
    private final Supplier<Object> bean;
    private final @Nullable Executor executor;
    private final KotlinSupport.@Nullable SuspendInvoker suspendInvoker;
    private final boolean singleValued;

    /**
     * @param method   the method
     * @param bean     the bean the method is invoked on
     * @param executor the executor a blocking method runs on, or {@code null} to run it on the
     *                 calling thread; a suspend method resumes on it too
     */
    ResolverMethod(ExecutableMethod<Object, Object> method, Supplier<Object> bean, @Nullable Executor executor) {
        this.method = method;
        this.bean = bean;
        this.executor = executor;
        this.suspendInvoker = method.isSuspend() ? new KotlinSupport.SuspendInvoker(executor) : null;
        this.singleValued = computeSingleValued(method);
    }

    ExecutableMethod<Object, Object> method() {
        return method;
    }

    /**
     * @return whether the method's declared result gives one value later, such as a
     * {@link CompletionStage} or a {@code Mono}, rather than a stream of values
     */
    boolean singleValued() {
        return singleValued;
    }

    private static boolean computeSingleValued(ExecutableMethod<Object, Object> method) {
        Class<?> type = declaredResultArgument(method).getType();
        return CompletionStage.class.isAssignableFrom(type)
                || Publishers.isSingle(type)
                || KOTLIN_DEFERRED.get(type);
    }

    @SuppressWarnings("java:S1452") // the type that the method declares is known only at runtime
    static Argument<?> declaredResultArgument(ExecutableMethod<?, ?> method) {
        if (method.isSuspend()) {
            Argument<?>[] arguments = method.getArguments();
            if (arguments.length > 0 && arguments[arguments.length - 1].getType().getName().equals(KotlinSupport.CONTINUATION)) {
                return arguments[arguments.length - 1].getFirstTypeVariable().orElse(Argument.OBJECT_ARGUMENT);
            }
        }
        return method.getReturnType().asArgument();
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
     * Invokes the method, on the executor when it blocks, within the context the operation
     * started in: data fetchers run on whichever thread completed the value of the parent field,
     * which may have none, or another.
     *
     * @param arguments         the arguments
     * @param adapter           adapts a result that is neither {@code null} nor a {@link CompletionStage}
     * @param propagatedContext the context the operation started in, or {@code null} to use the
     *                          current one
     * @return the result, or a {@link CompletionStage} of it
     */
    @Nullable Object invoke(Object[] arguments, ResultAdapter adapter, @Nullable PropagatedContext propagatedContext) {
        return invoke(arguments, adapter, propagatedContext, null);
    }

    /**
     * Invokes the method as {@link #invoke(Object[], ResultAdapter, PropagatedContext)} does, for a
     * field that may have a timeout.
     *
     * @param arguments         the arguments
     * @param adapter           adapts a result that is neither {@code null} nor a {@link CompletionStage}
     * @param propagatedContext the context the operation started in, or {@code null} to use the
     *                          current one
     * @param fetch             the fetch of the field, which gets what is started for the field
     *                          alone, or {@code null} if the field has no timeout
     * @return the result, or a {@link CompletionStage} of it
     */
    @Nullable Object invoke(Object[] arguments, ResultAdapter adapter, @Nullable PropagatedContext propagatedContext,
                            @Nullable FieldFetch fetch) {
        propagatedContext = OperationPropagatedContext.withCurrent(propagatedContext);
        if (executor == null) {
            if (propagatedContext == null) {
                return adaptInvocation(call(arguments), adapter, fetch);
            }
            return propagatedContext.propagate(() -> adaptInvocation(call(arguments), adapter, fetch));
        }
        PropagatedContext context = propagatedContext == null ? PropagatedContext.getOrEmpty() : propagatedContext;
        CompletableFuture<Object> future = new CompletableFuture<>();
        FutureTask<@Nullable Void> task = new FutureTask<>(() -> {
            try {
                context.propagate(() -> completeWith(future, adaptInvocation(call(arguments), adapter, fetch), fetch));
            } catch (Throwable e) {
                // of the method, or of restoring the context
                future.completeExceptionally(e);
            }
        }, null);
        // cancelling the result, when the operation is cancelled or times out, interrupts the
        // method if it runs, and stops it from running if it has not started
        future.whenComplete((r, e) -> {
            if (e instanceof CancellationException) {
                task.cancel(true);
            }
        });
        if (fetch != null) {
            fetch.onCancel(() -> {
                // the method first: completing the future runs what others added to it
                task.cancel(true);
                future.cancel(true);
            });
        }
        executor.execute(task);
        return future;
    }

    @SuppressWarnings("unchecked")
    private @Nullable Object adaptInvocation(@Nullable Object raw, ResultAdapter adapter, @Nullable FieldFetch fetch) {
        if (method.isSuspend() && raw instanceof CompletionStage<?> suspendStage) {
            own(fetch, suspendStage.toCompletableFuture());
            CompletableFuture<Object> adapted = suspendStage.thenCompose(value -> {
                Object res = adapter.adapt(value, fetch);
                if (res instanceof CompletionStage<?> nextStage) {
                    return (CompletionStage<Object>) nextStage;
                }
                return CompletableFuture.<Object>completedFuture(res);
            }).toCompletableFuture();
            adapted.whenComplete((r, e) -> {
                if (e instanceof CancellationException) {
                    suspendStage.toCompletableFuture().cancel(false);
                }
            });
            return adapted;
        }
        return adapter.adapt(raw, fetch);
    }

    private @Nullable Object call(Object[] arguments) {
        if (suspendInvoker != null) {
            return suspendInvoker.invoke(continuation -> {
                arguments[arguments.length - 1] = continuation;
                return method.invoke(bean.get(), arguments);
            });
        }
        return method.invoke(bean.get(), arguments);
    }

    /**
     * Registers a future that was made for the field alone, if the field has a timeout.
     */
    private static <T> CompletableFuture<T> own(@Nullable FieldFetch fetch, CompletableFuture<T> future) {
        return fetch == null ? future : fetch.own(future);
    }

    /**
     * Completes a future with a result, or as the stage does that the result is. Cancelling the
     * future cancels the stage when the operation is cancelled, but not when only the field timed
     * out: a stage that the method returned may be shared with other fields, and one that was
     * made for the field is registered with its fetch.
     */
    private static void completeWith(CompletableFuture<Object> future, @Nullable Object result, @Nullable FieldFetch fetch) {
        if (result instanceof CompletionStage<?> stage) {
            future.whenComplete((r, cancelErr) -> {
                if (cancelErr instanceof CancellationException && (fetch == null || !fetch.isCancelled())) {
                    stage.toCompletableFuture().cancel(false);
                }
            });
            stage.whenComplete((value, error) -> complete(future, value, error));
        } else {
            future.complete(result);
        }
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

        ResultAdapter FIELD_SINGLE = (result, fetch) -> adaptField(result, false, fetch);
        ResultAdapter FIELD_COLLECT = (result, fetch) -> adaptField(result, true, fetch);
        ResultAdapter SUBSCRIPTION_PUBLISHER = (result, fetch) -> {
            Publisher<?> publisher = publisher(result);
            if (publisher == null && result != null) {
                throw new IllegalStateException("A subscription method must return a Publisher, not " + result.getClass().getName());
            }
            return publisher;
        };
        ResultAdapter BATCH_SINGLE = (result, fetch) -> adaptBatch(result, true);
        ResultAdapter BATCH_COLLECT = (result, fetch) -> adaptBatch(result, false);

        /**
         * @param result the result
         * @param fetch  the fetch of the field, if it has a timeout
         * @return the adapted result
         */
        @Nullable Object adapt(@Nullable Object result, @Nullable FieldFetch fetch);

        /**
         * @param list         whether the field is a list
         * @param singleValued whether the method declares a result that gives one value, such as
         *                     a {@code Mono}, rather than a stream of values
         * @return the adapter of a field: optionals are unwrapped and a reactive result
         * becomes a {@link CompletionStage} of its value; a stream is collected for a list field
         */
        static ResultAdapter field(boolean list, boolean singleValued) {
            return (list && !singleValued) ? FIELD_COLLECT : FIELD_SINGLE;
        }

        /**
         * @return the adapter of a subscription field, which must give a publisher
         */
        static ResultAdapter subscription() {
            return SUBSCRIPTION_PUBLISHER;
        }

        /**
         * @param singleValued whether the method declares a result that gives one value, such as
         *                     a {@code Mono} of the whole batch, rather than a stream of the
         *                     value of each object
         * @return the adapter of a batch method, which gives a map or a list of values
         */
        static ResultAdapter batch(boolean singleValued) {
            return singleValued ? BATCH_SINGLE : BATCH_COLLECT;
        }

        private static @Nullable Object adaptField(@Nullable Object result, boolean collect, @Nullable FieldFetch fetch) {
            if (result == null) {
                return null;
            }
            if (result instanceof Optional<?> optional) {
                return optional.orElse(null);
            }
            if (result instanceof OptionalInt optionalInt) {
                return optionalInt.isPresent() ? optionalInt.getAsInt() : null;
            }
            if (result instanceof OptionalLong optionalLong) {
                return optionalLong.isPresent() ? optionalLong.getAsLong() : null;
            }
            if (result instanceof OptionalDouble optionalDouble) {
                return optionalDouble.isPresent() ? optionalDouble.getAsDouble() : null;
            }
            if (KOTLIN_DEFERRED.get(result.getClass())) {
                // runs already, or may be shared, as a future does: a timeout of the field leaves it alone
                return KotlinSupport.deferred(result);
            }
            Publisher<?> publisher = publisher(result);
            if (publisher != null) {
                return collect
                        ? own(fetch, Flux.from(publisher).collectList().toFuture())
                        : own(fetch, Mono.from(publisher).toFuture());
            }
            return result;
        }

        private static @Nullable Object adaptBatch(@Nullable Object result, boolean singleValued) {
            if (result == null) {
                return null;
            }
            if (KOTLIN_DEFERRED.get(result.getClass())) {
                return KotlinSupport.deferred(result);
            }
            Publisher<?> publisher = publisher(result);
            if (publisher == null) {
                return result;
            }
            return singleValued ? Mono.from(publisher).toFuture() : Flux.from(publisher).collectList().toFuture();
        }

        private static @Nullable Publisher<?> publisher(@Nullable Object result) {
            if (result == null) {
                return null;
            }
            if (result instanceof Publisher<?> publisher) {
                return publisher;
            }
            if (result instanceof Flow.Publisher<?> publisher) {
                return FlowAdapters.toPublisher(publisher);
            }
            Class<?> type = result.getClass();
            if (KOTLIN_FLOWS.get(type)) {
                return KotlinSupport.publisher(result);
            }
            if (Publishers.isConvertibleToPublisher(result)) {
                return Publishers.convertToPublisher(ConversionService.SHARED, result);
            }
            return null;
        }
    }
}
