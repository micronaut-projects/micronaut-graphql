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

import io.micronaut.context.annotation.Requires;
import io.micronaut.context.event.BeanCreatedEvent;
import io.micronaut.context.event.BeanCreatedEventListener;
import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.http.client.HttpClientRegistry;
import jakarta.inject.Singleton;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Counts the clients that are asked of the registry for an interface or a method.
 */
@Requires(property = "spec.name", value = "GraphQLClientBindingSpec")
@Singleton
public class RegistryRecorder implements BeanCreatedEventListener<HttpClientRegistry<?>> {

    private final AtomicInteger requests = new AtomicInteger();

    public int getRequests() {
        return requests.get();
    }

    @Override
    public HttpClientRegistry<?> onCreated(BeanCreatedEvent<HttpClientRegistry<?>> event) {
        Object registry = event.getBean();
        Set<Class<?>> types = new LinkedHashSet<>();
        for (Class<?> type = registry.getClass(); type != null; type = type.getSuperclass()) {
            types.addAll(Set.of(type.getInterfaces()));
        }
        return (HttpClientRegistry<?>) Proxy.newProxyInstance(getClass().getClassLoader(), types.toArray(Class<?>[]::new),
            (proxy, method, arguments) -> {
                if (method.getName().equals("getClient") && arguments.length == 1 && arguments[0] instanceof AnnotationMetadata) {
                    requests.incrementAndGet();
                }
                try {
                    return method.invoke(registry, arguments);
                } catch (InvocationTargetException e) {
                    throw e.getCause();
                }
            });
    }
}
