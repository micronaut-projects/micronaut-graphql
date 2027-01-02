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

import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.MethodElement;
import io.micronaut.inject.visitor.VisitorContext;
import org.jspecify.annotations.Nullable;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;

/**
 * Makes an incremental KSP compilation process again the source files of all the
 * {@code @GraphQLApi} classes, so that the processor writes the module from all of them.
 *
 * <p>Micronaut's KSP writer registers the outputs of an aggregating visitor, such as the module's
 * class, with no source file. An incremental KSP compilation then deletes those outputs after any
 * change, of a source file or of the classpath alone, but processes again only the files that
 * changed: the visitor would see none of the unchanged {@code @GraphQLApi} classes, and write no
 * module, or a module of only the classes that changed. KSP processes again every source file
 * that is associated with an output that it deletes, so the processor associates the files of
 * all the {@code @GraphQLApi} classes with the module's class, through the KSP
 * {@code CodeGenerator}. As with an aggregating annotation processor of javac or kapt, every
 * {@code @GraphQLApi} class is then processed again after each change.</p>
 *
 * <p>The processor reaches the {@code CodeGenerator} of Micronaut's KSP context by reflection, so
 * that it needs no KSP classes on the classpath of a javac or Groovy compilation.</p>
 *
 * @since 6.0.0
 */
final class KspSources {

    private static final String KOTLIN_VISITOR_CONTEXT = "io.micronaut.kotlin.processing.visitor.KotlinVisitorContext";

    private static final String KOTLIN_METHOD_ELEMENT = "io.micronaut.kotlin.processing.visitor.KotlinMethodElement";

    private KspSources() {
    }

    /**
     * @param context the visitor context
     * @return whether the compilation is a KSP compilation
     */
    static boolean isKsp(VisitorContext context) {
        return context.getClass().getName().equals(KOTLIN_VISITOR_CONTEXT);
    }

    /**
     * @param method a method
     * @return whether KSP gives it, as Kotlin declares it, rather than as its Java signature
     */
    static boolean isKsp(MethodElement method) {
        return method.getClass().getName().equals(KOTLIN_METHOD_ELEMENT);
    }

    /**
     * The source file of a class, read when the class is visited: KSP may invalidate the
     * elements of a round in a later one, but a file keeps its path once read.
     *
     * @param context the visitor context
     * @param type    a class of the sources
     * @return its KSP source file, if the compilation is a KSP compilation, otherwise null
     */
    static @Nullable Object file(VisitorContext context, ClassElement type) {
        if (!isKsp(context)) {
            return null;
        }
        try {
            Object declaration = declaration(type);
            Object file = method(declaration, "getContainingFile", 0).invoke(declaration);
            if (file != null) {
                // the path, which KSP reads when it associates the file with an output
                method(file, "getFilePath", 0).invoke(file);
            }
            return file;
        } catch (ReflectiveOperationException | RuntimeException e) {
            throw failure(e);
        }
    }

    /**
     * Associates the source files of the {@code @GraphQLApi} classes with the module's class, which
     * Micronaut wrote as an aggregating output, so that KSP processes them again whenever it
     * deletes the class.
     *
     * @param context   the visitor context of a KSP compilation
     * @param className the name of the module's class
     * @param files     the KSP source files of the module's {@code @GraphQLApi} classes
     */
    static void associate(VisitorContext context, String className, List<Object> files) {
        try {
            Object environment = field(context.getClass(), "environment").get(context);
            Object generator = method(environment, "getCodeGenerator", 0).invoke(environment);
            int dot = className.lastIndexOf('.');
            method(generator, "associate", 4).invoke(generator, files, className.substring(0, dot), className.substring(dot + 1), "class");
        } catch (ReflectiveOperationException | RuntimeException e) {
            throw failure(e);
        }
    }

    /**
     * @param type a class of a KSP compilation
     * @return whether KSP reads the class from a source file, which is not so if that cannot be told
     */
    static boolean isFromSource(ClassElement type) {
        try {
            Object declaration = declaration(type);
            // the containing file does not tell, as a class file is one too
            return !String.valueOf(method(declaration, "getOrigin", 0).invoke(declaration)).endsWith("_LIB");
        } catch (ReflectiveOperationException | RuntimeException e) {
            return false;
        }
    }

    /**
     * @return whether the type is sealed and Kotlin declares it: KSP does not report such a class as abstract
     */
    static boolean isKotlinSealed(ClassElement type) {
        try {
            return type.isSealed() && String.valueOf(method(declaration(type), "getOrigin", 0).invoke(declaration(type))).startsWith("KOTLIN");
        } catch (ReflectiveOperationException | RuntimeException e) {
            return false;
        }
    }

    private static Object declaration(ClassElement type) throws ReflectiveOperationException {
        Object nativeType = type.getNativeType();
        return nativeType.getClass().getMethod("getElement").invoke(nativeType);
    }

    private static IllegalStateException failure(Exception e) {
        return new IllegalStateException("The GraphQL annotation processor cannot associate the source files of the @GraphQLApi classes"
                + " with the module that it generates, which an incremental KSP compilation would then generate from the classes that"
                + " changed only. Check that the versions of micronaut-graphql-processor and of Micronaut's KSP support are"
                + " compatible: " + e, e);
    }

    private static Field field(Class<?> type, String name) throws NoSuchFieldException {
        for (Class<?> c = type; c != null; c = c.getSuperclass()) {
            try {
                Field field = c.getDeclaredField(name);
                field.setAccessible(true);
                return field;
            } catch (NoSuchFieldException e) {
                // a superclass may declare it
            }
        }
        throw new NoSuchFieldException(type.getName() + "." + name);
    }

    /**
     * @return a public method without parameters of an interface of the object, which its class,
     * internal to KSP, may not give access to
     */
    static Method method(Object object, String name) throws NoSuchMethodException {
        return method(object, name, 0);
    }

    /**
     * @return a public method of an interface of the object, which its class, internal to KSP,
     * may not give access to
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
        for (Method method : object.getClass().getMethods()) {
            if (method.getName().equals(name) && method.getParameterCount() == parameters) {
                return method;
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
