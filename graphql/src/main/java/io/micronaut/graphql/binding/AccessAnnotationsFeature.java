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

import io.micronaut.core.annotation.Internal;
import org.graalvm.nativeimage.ImageSingletons;
import org.graalvm.nativeimage.hosted.Feature;
import org.graalvm.nativeimage.hosted.RuntimeReflection;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.lang.classfile.Annotation;
import java.lang.classfile.AttributedElement;
import java.lang.classfile.Attributes;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.MethodModel;
import java.lang.constant.ConstantDescs;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Lets {@link PropertyAccess#isRestricted} find, in a native image, the access annotations that it
 * looks for by reflection: it registers the members of each type that the image can reach and that
 * has one. A type that it does not register has none, whatever a version of GraalVM tells about the
 * members of a type that is not registered, or only in part.
 *
 * <p>It reads the annotations from the class files, as reading them by reflection would initialize
 * classes of the application while the image is built.</p>
 *
 * @author Graeme Rocher
 * @since 6.0.0
 */
@Internal
public final class AccessAnnotationsFeature implements Feature {

    /**
     * The annotations known to be neither an access annotation nor annotated with one.
     */
    private final Set<Class<?>> otherAnnotations = ConcurrentHashMap.newKeySet();

    @Override
    public String getDescription() {
        return "Registers the types with access annotations, which GraphQL looks for by reflection";
    }

    @Override
    public void afterRegistration(AfterRegistrationAccess access) {
        ImageSingletons.add(ImageAccessAnnotations.class, new ImageAccessAnnotations());
    }

    @Override
    public void beforeAnalysis(BeforeAnalysisAccess access) {
        access.registerSubtypeReachabilityHandler((duringAnalysis, type) -> {
            if (hasAccessAnnotation(type)) {
                register(type);
            }
        }, Object.class);
    }

    /**
     * @param type a type
     * @return whether the type declares an access annotation, on itself or on a member that
     * {@link PropertyAccess} looks at, or its class file cannot be read, so that this is not known
     */
    boolean hasAccessAnnotation(Class<?> type) {
        ClassLoader loader = type.getClassLoader();
        // the class loader of the JDK is null
        if (loader == null || type.isArray() || type.isHidden() || Proxy.isProxyClass(type)) {
            return false;
        }
        byte[] classFile = classFile(type.getName(), loader);
        if (classFile == null) {
            return true;
        }
        try {
            return hasAccessAnnotation(ClassFile.of().parse(classFile), loader);
        } catch (IllegalArgumentException e) {
            // it is malformed, or of a later version of Java
            return true;
        }
    }

    private boolean hasAccessAnnotation(ClassModel type, ClassLoader loader) {
        return isAnnotated(type, loader)
                || type.fields().stream().anyMatch(field -> isAnnotated(field, loader))
                || type.methods().stream().anyMatch(method -> isAnnotatedAccessorOrConstructor(method, loader))
                || type.findAttribute(Attributes.record()).stream().flatMap(components -> components.components().stream())
                        .anyMatch(component -> isAnnotated(component, loader));
    }

    private boolean isAnnotatedAccessorOrConstructor(MethodModel method, ClassLoader loader) {
        if (method.methodName().equalsString(ConstantDescs.INIT_NAME)) {
            return method.findAttribute(Attributes.runtimeVisibleParameterAnnotations()).stream()
                    .flatMap(annotations -> annotations.parameterAnnotations().stream())
                    .anyMatch(annotations -> hasAccessAnnotation(annotations, loader));
        }
        return method.methodTypeSymbol().parameterCount() == 0 && isAnnotated(method, loader);
    }

    private boolean isAnnotated(AttributedElement element, ClassLoader loader) {
        return hasAccessAnnotation(annotations(element), loader);
    }

    private boolean hasAccessAnnotation(List<Annotation> annotations, ClassLoader loader) {
        Set<Class<?>> seen = new HashSet<>();
        if (annotations.stream().anyMatch(annotation -> isAccessAnnotation(name(annotation), loader, seen))) {
            return true;
        }
        otherAnnotations.addAll(seen);
        return false;
    }

    /**
     * @param loader the class loader of the class with the annotation
     * @param seen   the annotations looked into, as an annotation may be annotated with itself
     * @return whether an annotation is an access annotation, or is annotated with one, or this is
     * not known
     */
    private boolean isAccessAnnotation(String name, ClassLoader loader, Set<Class<?>> seen) {
        if (AccessRule.ANNOTATIONS.contains(name)) {
            return true;
        }
        Class<?> annotation;
        try {
            annotation = Class.forName(name, false, loader);
        } catch (ClassNotFoundException e) {
            // the JVM leaves out an annotation whose class is missing, too
            return false;
        } catch (LinkageError e) {
            return true;
        }
        ClassLoader annotationLoader = annotation.getClassLoader();
        // the class loader of the JDK is null
        if (annotationLoader == null || otherAnnotations.contains(annotation) || !seen.add(annotation)) {
            return false;
        }
        byte[] classFile = classFile(name, annotationLoader);
        return classFile == null || annotations(ClassFile.of().parse(classFile)).stream()
                .anyMatch(meta -> isAccessAnnotation(name(meta), annotationLoader, seen));
    }

    private static String name(Annotation annotation) {
        String descriptor = annotation.className().stringValue();
        return descriptor.substring(1, descriptor.length() - 1).replace('/', '.');
    }

    private static List<Annotation> annotations(AttributedElement element) {
        return element.findAttribute(Attributes.runtimeVisibleAnnotations())
                .map(attribute -> attribute.annotations()).orElse(List.of());
    }

    private static byte @Nullable [] classFile(String name, ClassLoader loader) {
        try (InputStream input = loader.getResourceAsStream(name.replace('.', '/') + ".class")) {
            return input == null ? null : input.readAllBytes();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static void register(Class<?> type) {
        RuntimeReflection.register(type);
        RuntimeReflection.registerAllDeclaredMethods(type);
        RuntimeReflection.registerAllDeclaredFields(type);
        RuntimeReflection.registerAllDeclaredConstructors(type);
        if (type.isRecord()) {
            RuntimeReflection.registerAllRecordComponents(type);
        }
        try {
            for (Method method : type.getDeclaredMethods()) {
                if (method.getParameterCount() == 0) {
                    // GraphQL Java calls a getter that it finds, for a type without an introspection
                    RuntimeReflection.register(method);
                }
            }
            // it may have the method that the introspection of the type creates it with
            PropertyAccess.companions(type).flatMap(companion -> PropertyAccess.hierarchy(companion).stream()).forEach(companion -> {
                RuntimeReflection.register(companion);
                RuntimeReflection.registerAllDeclaredMethods(companion);
            });
        } catch (LinkageError e) {
            // a class that the type names is missing: the lookup in the image fails too, which denies
            // the property
        }
    }
}
