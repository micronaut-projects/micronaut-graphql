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

import graphql.execution.ExecutionStrategyParameters;
import graphql.execution.MergedField;
import graphql.execution.incremental.DeferredExecution;
import graphql.incremental.DeferPayload;
import graphql.incremental.DelayedIncrementalPartialResult;
import graphql.incremental.IncrementalPayload;
import io.micronaut.core.annotation.Internal;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The deferred fragments of an execution that GraphQL Java has yet to deliver, each at its path,
 * so that a timeout can be reported for each of them, at its path. Fragments of the same path and
 * label, such as two unlabeled ones of one object, are each pending until each is delivered. The
 * {@link OperationTypeInstrumentation} records each fragment as GraphQL Java finds it, when the
 * execution's {@link graphql.GraphQLContext} holds this under {@link #KEY}, and the executor
 * removes each one that is delivered.
 *
 * @author Graeme Rocher
 * @since 6.0.0
 */
@Internal
final class DeferredFragments {

    /**
     * The {@link graphql.GraphQLContext} key under which the fragments are recorded.
     */
    static final String KEY = DeferredFragments.class.getName();

    // guarded by this, in the order they were found: the deferred executions of each fragment,
    // by identity, as GraphQL Java keeps one for each @defer, and those of two unlabeled @defer
    // are equal
    private final Map<Fragment, List<DeferredExecution>> pending = new LinkedHashMap<>();

    /**
     * Records the deferred fragments of an object that GraphQL Java executes: those of the fields
     * that it defers, which are deferred wherever the selection set names them.
     *
     * @param parameters the parameters of the execution of the object
     */
    void found(ExecutionStrategyParameters parameters) {
        List<DeferredExecution> found = null;
        for (MergedField field : parameters.getFields().getSubFieldsList()) {
            List<DeferredExecution> executions = field.getDeferredExecutions();
            if (!executions.isEmpty() && field.getFieldsCount() <= executions.size()) {
                if (found == null) {
                    found = new ArrayList<>(executions.size());
                }
                for (DeferredExecution execution : executions) {
                    // a fragment of several fields is one deferred execution
                    if (!containsSame(found, execution)) {
                        found.add(execution);
                    }
                }
            }
        }
        if (found != null) {
            List<Object> path = parameters.getPath().toList();
            synchronized (this) {
                for (DeferredExecution execution : found) {
                    List<DeferredExecution> executions = pending.computeIfAbsent(new Fragment(path, execution.getLabel()),
                            fragment -> new ArrayList<>(1));
                    if (!containsSame(executions, execution)) {
                        executions.add(execution);
                    }
                }
            }
        }
    }

    /**
     * Removes the deferred fragments that a payload delivers.
     *
     * @param payload the payload
     */
    void delivered(DelayedIncrementalPartialResult payload) {
        List<IncrementalPayload> items = payload.getIncremental();
        if (items == null) {
            return;
        }
        synchronized (this) {
            for (IncrementalPayload item : items) {
                if (item instanceof DeferPayload) {
                    // one of the fragments of its path and label, which are alike to a timeout
                    Fragment fragment = new Fragment(item.getPath(), item.getLabel());
                    List<DeferredExecution> executions = pending.get(fragment);
                    if (executions != null) {
                        executions.remove(executions.size() - 1);
                        if (executions.isEmpty()) {
                            pending.remove(fragment);
                        }
                    }
                }
            }
        }
    }

    /**
     * @return the deferred fragments that have not been delivered
     */
    synchronized List<Fragment> pending() {
        List<Fragment> fragments = new ArrayList<>(pending.size());
        pending.forEach((fragment, executions) -> {
            for (int i = 0; i < executions.size(); i++) {
                fragments.add(fragment);
            }
        });
        return fragments;
    }

    private static boolean containsSame(List<DeferredExecution> executions, DeferredExecution execution) {
        for (DeferredExecution known : executions) {
            if (known == execution) {
                return true;
            }
        }
        return false;
    }

    /**
     * A deferred fragment.
     *
     * @param path  the path of the object it is part of
     * @param label its label, if it has one
     */
    record Fragment(List<Object> path, @Nullable String label) {
    }

}
