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
package io.micronaut.graphql;

import graphql.GraphQLContext;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.propagation.PropagatedContext;
import io.micronaut.core.propagation.PropagatedContextElement;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.function.Supplier;

/**
 * The propagated context of an operation: the context it started in, which the executor puts in
 * the GraphQL context of the operation, with an element of its own, so that the elements that a
 * data fetcher adds on top of it, such as the span of its field, can be told from those of the
 * context of whatever else the thread that runs the data fetcher runs.
 *
 * @author Graeme Rocher
 * @since 6.0.0
 */
@Internal
public final class OperationPropagatedContext {

    private OperationPropagatedContext() {
    }

    /**
     * @param started the context the operation started in, if any
     * @return the context of the operation
     */
    static PropagatedContext start(@Nullable PropagatedContext started) {
        return (started == null ? PropagatedContext.empty() : started).plus(new Operation());
    }

    /**
     * @param context the GraphQL context of an operation
     * @return the propagated context of the operation, or else the current one
     */
    public static PropagatedContext of(GraphQLContext context) {
        PropagatedContext operation = context.get(PropagatedContext.class);
        return operation == null ? PropagatedContext.getOrEmpty() : operation;
    }

    /**
     * The context of the operation, with the elements that were added on top of it in the
     * current one, such as the span of a field, which come last and so take precedence. The
     * elements of a current context that is not built on that of the operation are not taken:
     * the thread can be running in the context of something else, such as another request. Nor
     * are they when the current context is that of another operation started within this one,
     * whose context is built on this one's: the elements of the inner operation are not this
     * one's.
     *
     * @param operation the context of the operation, or {@code null}
     * @return the context to run in, or {@code null} to run in the current one
     */
    public static @Nullable PropagatedContext withCurrent(@Nullable PropagatedContext operation) {
        if (operation == null) {
            return null;
        }
        Operation marker = lastOperation(operation.getAllElements());
        PropagatedContext current = PropagatedContext.getOrEmpty();
        if (marker == null || current == operation) {
            return operation;
        }
        List<PropagatedContextElement> elements = current.getAllElements();
        for (int i = elements.size() - 1; i >= 0; i--) {
            if (elements.get(i) instanceof Operation found) {
                if (found != marker) {
                    // the context of another operation, though it may be built on this one
                    return operation;
                }
                PropagatedContext context = operation;
                for (PropagatedContextElement element : elements.subList(i + 1, elements.size())) {
                    context = context.plus(element);
                }
                return context;
            }
        }
        return operation;
    }

    /**
     * Calls a function in the context of the operation, as its resolver methods run, on whatever
     * thread this is called.
     *
     * @param operation the context of the operation, or {@code null} to call it in the current one
     * @param function  the function
     * @param <T>       the type of its result
     * @return the result of the function
     * @see #withCurrent(PropagatedContext)
     */
    public static <T extends @Nullable Object> T call(@Nullable PropagatedContext operation, Supplier<T> function) {
        PropagatedContext context = withCurrent(operation);
        return context == null ? function.get() : context.propagate(function);
    }

    /**
     * Calls a batch function in the context of the operation, as {@link #call} does, keeping what
     * an instrumentation put on the current one for this batch, such as its span.
     *
     * @param operation the context of the operation, or {@code null} to call it in the current one
     * @param function  the batch function
     * @param <T>       the type of its result
     * @return the result of the function
     */
    static <T extends @Nullable Object> T callBatch(@Nullable PropagatedContext operation, Supplier<T> function) {
        PropagatedContext context = withCurrent(operation);
        if (context == null) {
            return function.get();
        }
        List<PropagatedContextElement> current = PropagatedContext.getOrEmpty().getAllElements();
        if (!current.isEmpty() && current.getLast() instanceof BatchElement batch
                && !context.getAllElements().contains(batch.element())) {
            context = context.plus(batch.element());
        }
        return context.propagate(function);
    }

    /**
     * @return the marker of the innermost operation of a context, which the operations started
     * within others add last
     */
    private static @Nullable Operation lastOperation(List<PropagatedContextElement> elements) {
        for (int i = elements.size() - 1; i >= 0; i--) {
            if (elements.get(i) instanceof Operation operation) {
                return operation;
            }
        }
        return null;
    }

    /**
     * What an instrumentation puts last on the current context while it dispatches a batch.
     *
     * @param element the element that the batch function is to see
     */
    public record BatchElement(PropagatedContextElement element) implements PropagatedContextElement {
    }

    /**
     * Marks the context of one operation. Equal only to itself.
     */
    private static final class Operation implements PropagatedContextElement {
    }
}
