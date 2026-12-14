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
package io.micronaut.graphql.processor;

import io.micronaut.graphql.annotation.GraphQLApi;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.visitor.VisitorContext;
import org.jspecify.annotations.Nullable;

import java.lang.reflect.Method;
import java.util.Iterator;
import java.util.Set;
import java.util.TreeSet;

/**
 * Finds the {@code @GraphQLApi} classes of all the sources of a KSP compilation. An incremental KSP
 * compilation gives the visitor only the classes of the files that changed, and deletes the
 * outputs that the processor aggregates from all of them, which the processor writes again: from
 * every {@code @GraphQLApi} class, the unchanged ones included.
 *
 * <p>Micronaut's KSP context gives the KSP resolver, whose files are all the sources, as
 * {@code getResolver()}. This class reaches it by reflection, so that the processor needs no KSP
 * classes on the classpath of a javac or Groovy compilation.</p>
 *
 * @since 6.0.0
 */
final class KspSources {

    private static final String KOTLIN_VISITOR_CONTEXT = "io.micronaut.kotlin.processing.visitor.KotlinVisitorContext";

    private KspSources() {
    }

    /**
     * @param context the visitor context
     * @return the names of the {@code @GraphQLApi} classes of all the sources, if the compilation
     * is a KSP compilation, otherwise none
     */
    static Set<String> apiClasses(VisitorContext context) {
        Set<String> names = new TreeSet<>();
        if (!context.getClass().getName().equals(KOTLIN_VISITOR_CONTEXT)) {
            return names;
        }
        Set<String> packages = new TreeSet<>();
        try {
            Object resolver = context.getClass().getMethod("getResolver").invoke(context);
            Object files = method(resolver, "getAllFiles").invoke(resolver);
            Iterator<?> iterator = (Iterator<?>) iterator(files);
            while (iterator.hasNext()) {
                Object file = iterator.next();
                Object packageName = method(file, "getPackageName").invoke(file);
                packages.add((String) method(packageName, "asString").invoke(packageName));
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            throw new IllegalStateException("The GraphQL annotation processor cannot list the sources of the KSP compilation, to"
                    + " find its @GraphQLApi classes: " + e, e);
        }
        for (String aPackage : packages) {
            for (ClassElement api : context.getClassElements(aPackage, GraphQLApi.class.getName())) {
                names.add(api.getName());
            }
        }
        return names;
    }

    private static Object iterator(Object sequence) throws ReflectiveOperationException {
        return method(sequence, "iterator").invoke(sequence);
    }

    /**
     * @return a public method of an interface of the object, which its class, internal to KSP,
     * may not give access to
     */
    private static Method method(Object object, String name) throws NoSuchMethodException {
        for (Class<?> type = object.getClass(); type != null; type = type.getSuperclass()) {
            for (Class<?> iface : type.getInterfaces()) {
                Method method = find(iface, name);
                if (method != null) {
                    return method;
                }
            }
        }
        return object.getClass().getMethod(name);
    }

    private static @Nullable Method find(Class<?> iface, String name) {
        for (Method method : iface.getMethods()) {
            if (method.getName().equals(name) && method.getParameterCount() == 0) {
                return method;
            }
        }
        for (Class<?> parent : iface.getInterfaces()) {
            Method method = find(parent, name);
            if (method != null) {
                return method;
            }
        }
        return null;
    }
}
