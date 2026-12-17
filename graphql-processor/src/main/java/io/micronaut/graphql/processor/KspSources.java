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
    private static final String KS_CLASS_DECLARATION = "com.google.devtools.ksp.symbol.KSClassDeclaration";

    private KspSources() {
    }

    /**
     * @param context the visitor context
     * @return the names of the {@code @GraphQLApi} classes of all the sources, if the compilation
     * is a KSP compilation, otherwise none
     */
    static Set<String> apiClasses(VisitorContext context) {
        Set<String> names = new TreeSet<>();
        for (String name : classes(context)) {
            // the stereotype, which an annotation mapped to @GraphQLApi gives too, such as that of MicroProfile GraphQL
            context.getClassElement(name).filter(type -> type.hasStereotype(GraphQLApi.class)).ifPresent(type -> names.add(name));
        }
        return names;
    }

    /**
     * @param context the visitor context
     * @return the names of the classes declared in all the sources, if the compilation is a KSP
     * compilation, otherwise none
     */
    static Set<String> classes(VisitorContext context) {
        Set<String> names = new TreeSet<>();
        if (!context.getClass().getName().equals(KOTLIN_VISITOR_CONTEXT)) {
            return names;
        }
        try {
            Object resolver = context.getClass().getMethod("getResolver").invoke(context);
            // the files of an incremental compilation are those that changed: the classes of their
            // packages, the unchanged ones included, are read from the resolver
            Set<String> packages = new TreeSet<>();
            Iterator<?> files = (Iterator<?>) iterator(method(resolver, "getAllFiles").invoke(resolver));
            while (files.hasNext()) {
                Object file = files.next();
                Object packageName = method(file, "getPackageName").invoke(file);
                packages.add((String) method(packageName, "asString").invoke(packageName));
            }
            Method declarationsFromPackage = method(resolver, "getDeclarationsFromPackage", 1);
            for (String aPackage : packages) {
                declarations((Iterator<?>) iterator(declarationsFromPackage.invoke(resolver, aPackage)), names);
            }
        } catch (ReflectiveOperationException | RuntimeException e) {
            throw new IllegalStateException("The GraphQL annotation processor cannot list the sources of the KSP compilation, to"
                    + " find its @GraphQLApi classes: " + e, e);
        }
        return names;
    }

    /**
     * Adds the names of the classes among declarations, and of the classes they declare.
     */
    private static void declarations(Iterator<?> declarations, Set<String> names) throws ReflectiveOperationException {
        while (declarations.hasNext()) {
            Object declaration = declarations.next();
            if (!implementsInterface(declaration.getClass(), KS_CLASS_DECLARATION)) {
                continue;
            }
            Object name = method(declaration, "getQualifiedName").invoke(declaration);
            if (name != null) {
                names.add((String) method(name, "asString").invoke(name));
            }
            declarations((Iterator<?>) iterator(method(declaration, "getDeclarations").invoke(declaration)), names);
        }
    }

    private static boolean implementsInterface(@Nullable Class<?> type, String name) {
        for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            for (Class<?> iface : current.getInterfaces()) {
                if (iface.getName().equals(name) || implementsInterface(iface, name)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static Object iterator(Object sequence) throws ReflectiveOperationException {
        return method(sequence, "iterator").invoke(sequence);
    }

    /**
     * @return a public method without parameters of an interface of the object, which its class,
     * internal to KSP, may not give access to
     */
    private static Method method(Object object, String name) throws NoSuchMethodException {
        return method(object, name, 0);
    }

    /**
     * @return a public method of an interface of the object with the number of parameters, which
     * its class, internal to KSP, may not give access to
     */
    private static Method method(Object object, String name, int parameters) throws NoSuchMethodException {
        for (Class<?> type = object.getClass(); type != null; type = type.getSuperclass()) {
            for (Class<?> iface : type.getInterfaces()) {
                Method method = find(iface, name, parameters);
                if (method != null) {
                    return method;
                }
            }
        }
        throw new NoSuchMethodException(object.getClass().getName() + "." + name);
    }

    private static @Nullable Method find(Class<?> iface, String name, int parameters) {
        for (Method method : iface.getMethods()) {
            if (method.getName().equals(name) && method.getParameterCount() == parameters) {
                return method;
            }
        }
        for (Class<?> parent : iface.getInterfaces()) {
            Method method = find(parent, name, parameters);
            if (method != null) {
                return method;
            }
        }
        return null;
    }
}
