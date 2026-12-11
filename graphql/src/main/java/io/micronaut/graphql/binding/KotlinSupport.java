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

import io.micronaut.core.reflect.ClassUtils;
import io.micronaut.core.util.KotlinUtils;
import kotlin.Result;
import kotlin.coroutines.Continuation;
import kotlin.coroutines.CoroutineContext;
import kotlin.coroutines.EmptyCoroutineContext;
import kotlinx.coroutines.flow.Flow;
import kotlinx.coroutines.reactive.ReactiveFlowKt;
import org.reactivestreams.Publisher;

import java.util.concurrent.CompletableFuture;
import java.util.function.Function;

/**
 * Invokes Kotlin {@code suspend} resolver methods and adapts Kotlin {@code Flow} results. The
 * class is loaded only for a Kotlin method or result, so Kotlin is not needed otherwise.
 *
 * @since 6.0.0
 */
final class KotlinSupport {

    /**
     * The name of the type of a suspend method's last parameter.
     */
    static final String CONTINUATION = "kotlin.coroutines.Continuation";

    private static final String FLOW = "kotlinx.coroutines.flow.Flow";
    private static final boolean REACTIVE_FLOW = ClassUtils.isPresent("kotlinx.coroutines.reactive.ReactiveFlowKt", KotlinSupport.class.getClassLoader());

    private KotlinSupport() {
    }

    /**
     * Invokes a suspend method.
     *
     * @param invocation invokes the method with the continuation as its last argument
     * @return the method's result
     */
    static CompletableFuture<Object> invokeSuspend(Function<Continuation<Object>, Object> invocation) {
        CompletableFuture<Object> future = new CompletableFuture<>();
        Continuation<Object> continuation = new Continuation<>() {
            @Override
            public CoroutineContext getContext() {
                return EmptyCoroutineContext.INSTANCE;
            }

            @Override
            public void resumeWith(Object result) {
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
                future.complete(result);
            }
        } catch (Throwable e) {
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
        return ReactiveFlowKt.asPublisher((Flow<Object>) flow, EmptyCoroutineContext.INSTANCE);
    }

    /**
     * Tells a Kotlin {@code Flow} by the names of the types a class implements, so that no
     * Kotlin class is loaded.
     *
     * @param type a class
     * @return whether it implements {@code kotlinx.coroutines.flow.Flow}
     */
    static boolean isFlow(Class<?> type) {
        for (Class<?> candidate = type; candidate != null; candidate = candidate.getSuperclass()) {
            for (Class<?> implemented : candidate.getInterfaces()) {
                if (implemented.getName().equals(FLOW) || isFlow(implemented)) {
                    return true;
                }
            }
        }
        return false;
    }
}
