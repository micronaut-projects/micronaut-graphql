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

import io.micronaut.core.propagation.PropagatedContext;
import io.micronaut.core.util.KotlinUtils;
import kotlin.Result;
import kotlin.coroutines.Continuation;
import kotlin.coroutines.CoroutineContext;
import kotlin.coroutines.EmptyCoroutineContext;
import kotlinx.coroutines.CompletableJob;
import kotlinx.coroutines.Deferred;
import kotlinx.coroutines.JobKt;
import kotlinx.coroutines.ThreadContextElement;
import kotlinx.coroutines.flow.Flow;
import kotlinx.coroutines.reactive.ReactiveFlowKt;
import org.jspecify.annotations.Nullable;
import org.reactivestreams.Publisher;

import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;

/**
 * Invokes Kotlin {@code suspend} resolver methods and adapts Kotlin {@code Flow} and
 * {@code Deferred} results. The class is loaded only for a Kotlin method or result, so Kotlin
 * is not needed otherwise.
 *
 * @since 6.0.0
 */
final class KotlinSupport {

    /**
     * The name of the type of a suspend method's last parameter.
     */
    static final String CONTINUATION = "kotlin.coroutines.Continuation";

    private static final String FLOW = "kotlinx.coroutines.flow.Flow";
    private static final String DEFERRED = "kotlinx.coroutines.Deferred";
    private static final boolean REACTIVE_FLOW = probeReactiveFlow();

    private KotlinSupport() {
    }

    private static boolean probeReactiveFlow() {
        try {
            ReactiveFlowKt.class.getName();
            return true;
        } catch (LinkageError _) {
            return false;
        }
    }

    /**
     * Invokes a suspend method, propagating Micronaut's {@link PropagatedContext} and linking
     * coroutine cancellation to the returned future.
     *
     * @param invocation invokes the method with the continuation as its last argument
     * @return the method's result
     */
    static CompletableFuture<Object> invokeSuspend(Function<Continuation<Object>, @Nullable Object> invocation) {
        CompletableFuture<Object> future = new CompletableFuture<>();
        PropagatedContext propagatedContext = PropagatedContext.getOrEmpty();
        CompletableJob job = JobKt.Job(null);
        CoroutineContext coroutineContext = job.plus(new MicronautContextElement(propagatedContext));
        future.whenComplete((r, e) -> {
            if (e instanceof CancellationException) {
                job.cancel(null);
            }
        });
        Continuation<Object> continuation = new Continuation<>() {
            @Override
            public CoroutineContext getContext() {
                return coroutineContext;
            }

            @Override
            public void resumeWith(Object result) {
                job.complete();
                if (result instanceof Result.Failure failure) {
                    future.completeExceptionally(failure.exception);
                } else {
                    future.complete(result);
                }
            }
        };
        try {
            Object result = invocation.apply(continuation);
            if (!KotlinUtils.isKotlinCoroutineSuspended(result)) {
                job.complete();
                future.complete(result);
            }
        } catch (Throwable e) {
            job.completeExceptionally(e);
            future.completeExceptionally(e);
        }
        return future;
    }

    /**
     * @param flow a Kotlin {@code Flow}, see {@link #isFlow(Class)}
     * @return the flow as a publisher
     */
    @SuppressWarnings("unchecked")
    static Publisher<?> publisher(Object flow) {
        if (!REACTIVE_FLOW) {
            throw new IllegalStateException("A resolver method that returns a Kotlin Flow needs kotlinx-coroutines-reactive on the classpath");
        }
        PropagatedContext propagatedContext = PropagatedContext.getOrEmpty();
        CoroutineContext coroutineContext = propagatedContext.isBound()
                ? new MicronautContextElement(propagatedContext)
                : EmptyCoroutineContext.INSTANCE;
        return ReactiveFlowKt.asPublisher((Flow<Object>) flow, coroutineContext);
    }

    /**
     * Adapts a Kotlin {@code Deferred} to a {@link CompletableFuture}, propagating cancellation.
     *
     * @param deferred a {@code kotlinx.coroutines.Deferred}
     * @return a future completing with the deferred value
     */
    @SuppressWarnings("unchecked")
    static CompletableFuture<Object> deferred(Object deferred) {
        Deferred<Object> d = (Deferred<Object>) deferred;
        // a deferred created with CoroutineStart.LAZY runs only once started, which waiting on its
        // completion does not do; starting one that runs already does nothing
        d.start();
        CompletableFuture<Object> future = new CompletableFuture<>();
        d.invokeOnCompletion(cause -> {
            if (cause != null) {
                future.completeExceptionally(cause);
            } else {
                try {
                    future.complete(d.getCompleted());
                } catch (Throwable e) {
                    future.completeExceptionally(e);
                }
            }
            return kotlin.Unit.INSTANCE;
        });
        future.whenComplete((r, e) -> {
            if (e instanceof CancellationException) {
                d.cancel(null);
            }
        });
        return future;
    }

    /**
     * Tells a Kotlin {@code Flow} by the names of the types a class implements, so that no
     * Kotlin class is loaded.
     *
     * @param type a class
     * @return whether it implements {@code kotlinx.coroutines.flow.Flow}
     */
    static boolean isFlow(Class<?> type) {
        return implementsNamedInterface(type, FLOW);
    }

    /**
     * @param type a class
     * @return whether it implements {@code kotlinx.coroutines.Deferred}
     */
    static boolean isDeferred(Class<?> type) {
        return implementsNamedInterface(type, DEFERRED);
    }

    private static boolean implementsNamedInterface(Class<?> type, String interfaceName) {
        if (type.getName().equals(interfaceName)) {
            // the interface itself, as a resolver method declares it
            return true;
        }
        for (Class<?> candidate = type; candidate != null; candidate = candidate.getSuperclass()) {
            for (Class<?> implemented : candidate.getInterfaces()) {
                if (implemented.getName().equals(interfaceName) || implementsNamedInterface(implemented, interfaceName)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static final class MicronautContextElement implements ThreadContextElement<PropagatedContext.Scope> {

        private static final CoroutineContext.Key<MicronautContextElement> KEY = new CoroutineContext.Key<>() {
        };

        private final PropagatedContext propagatedContext;

        private MicronautContextElement(PropagatedContext propagatedContext) {
            this.propagatedContext = propagatedContext;
        }

        @Override
        public CoroutineContext.Key<?> getKey() {
            return KEY;
        }

        @Override
        public PropagatedContext.Scope updateThreadContext(CoroutineContext context) {
            return propagatedContext.propagate();
        }

        @Override
        public void restoreThreadContext(CoroutineContext context, PropagatedContext.Scope oldState) {
            oldState.close();
        }

        @Override
        public <R> R fold(R initial, kotlin.jvm.functions.Function2<? super R, ? super CoroutineContext.Element, ? extends R> operation) {
            return ThreadContextElement.DefaultImpls.fold(this, initial, operation);
        }

        @Override
        public <E extends CoroutineContext.Element> @Nullable E get(CoroutineContext.Key<E> key) {
            return ThreadContextElement.DefaultImpls.get(this, key);
        }

        @Override
        public CoroutineContext minusKey(CoroutineContext.Key<?> key) {
            return ThreadContextElement.DefaultImpls.minusKey(this, key);
        }

        @Override
        public CoroutineContext plus(CoroutineContext context) {
            return ThreadContextElement.DefaultImpls.plus(this, context);
        }
    }
}
