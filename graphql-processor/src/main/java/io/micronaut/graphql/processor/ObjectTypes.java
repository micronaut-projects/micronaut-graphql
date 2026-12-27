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

import graphql.language.ObjectTypeDefinition;
import graphql.language.Type;
import graphql.language.TypeDefinition;
import graphql.language.TypeName;
import graphql.language.UnionTypeDefinition;
import graphql.schema.idl.TypeDefinitionRegistry;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.visitor.VisitorContext;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Finds the object types of the schema that the values of its interfaces and unions can have, and
 * the Java classes of such values, as the runtime resolves them.
 *
 * @since 6.0.0
 */
final class ObjectTypes {

    /**
     * The packages of the platform and of the language runtimes, those of the runtime's
     * {@code ClassNameTypeResolver}.
     */
    private static final List<String> PLATFORM_PACKAGES = List.of("java.", "javax.", "jdk.", "sun.", "kotlin.", "groovy.", "scala.", "io.micronaut.aop.");

    private final VisitorContext context;
    private final TypeDefinitionRegistry registry;
    private final Map<String, Set<String>> possibleTypes = new HashMap<>();

    /**
     * @param context  the visitor context
     * @param registry the types of the schema
     */
    ObjectTypes(VisitorContext context, TypeDefinitionRegistry registry) {
        this.context = context;
        this.registry = registry;
    }

    /**
     * @param type          the Java type of a field of an interface or union type
     * @param possibleTypes the object types that a value of the field can have
     * @return the Java types that the values of the field can have: the type itself if it is
     * concrete, the permitted subtypes of a sealed type, and the classes of the type's package
     * named after its possible types
     */
    Collection<ClassElement> implementations(ClassElement type, Set<String> possibleTypes) {
        Map<String, ClassElement> implementations = new LinkedHashMap<>();
        addClasses(type, implementations);
        if (!type.isSealed() && (type.isInterface() || type.isAbstract())) {
            for (String possibleType : possibleTypes) {
                context.getClassElement(type.getPackageName() + "." + possibleType)
                        .filter(candidate -> candidate.isAssignable(type))
                        .ifPresent(candidate -> addClasses(candidate, implementations));
            }
        }
        return implementations.values();
    }

    private static void addClasses(ClassElement type, Map<String, ClassElement> implementations) {
        if (type.isSealed()) {
            SealedHierarchy.of(type, true).concrete().forEach(subtype -> implementations.putIfAbsent(subtype.getName(), subtype));
        }
        if (!type.isInterface() && !type.isAbstract()) {
            implementations.putIfAbsent(type.getName(), type);
        }
    }

    /**
     * @param type the Java type of a field of an interface or union type
     * @return whether the {@link #implementations} are the only classes that a value can have
     */
    static boolean isClosed(ClassElement type) {
        return type.isSealed() && SealedHierarchy.of(type, true).isClosed();
    }

    /**
     * @param type a class or interface
     * @return the object type that the runtime resolves a value of the type to: the first object
     * type that the type, its superclasses or their interfaces are named after, skipping, as the
     * runtime's {@code ClassNameTypeResolver} does, the types of the platform and of the language
     * runtimes, such as {@code java.lang.Record}
     */
    @Nullable String objectType(ClassElement type) {
        for (ClassElement current = type; current != null && !current.getName().equals(Object.class.getName());
             current = current.getSuperType().orElse(null)) {
            String name = isPlatformType(current) ? null : JavaTypes.graphQLName(current);
            if (name != null && registry.getTypeOrNull(name) instanceof ObjectTypeDefinition) {
                return name;
            }
            String fromInterfaces = objectType(current.getInterfaces());
            if (fromInterfaces != null) {
                return fromInterfaces;
            }
        }
        return null;
    }

    private @Nullable String objectType(Collection<ClassElement> interfaces) {
        for (ClassElement iface : interfaces) {
            if (isPlatformType(iface)) {
                continue;
            }
            String name = JavaTypes.graphQLName(iface);
            if (registry.getTypeOrNull(name) instanceof ObjectTypeDefinition) {
                return name;
            }
            String nested = objectType(iface.getInterfaces());
            if (nested != null) {
                return nested;
            }
        }
        return null;
    }

    /**
     * @param type a class or interface
     * @return whether it belongs to the platform or to a language runtime, which the runtime does
     * not resolve object types by
     */
    private static boolean isPlatformType(ClassElement type) {
        String name = type.getName();
        for (String prefix : PLATFORM_PACKAGES) {
            if (name.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    /**
     * @param abstractType an interface or union type of the schema
     * @return the object types that a value of it can have
     */
    Set<String> possibleTypes(TypeDefinition<?> abstractType) {
        return possibleTypes.computeIfAbsent(abstractType.getName(), name -> findPossibleTypes(abstractType));
    }

    private Set<String> findPossibleTypes(TypeDefinition<?> abstractType) {
        Set<String> types = new HashSet<>();
        if (abstractType instanceof UnionTypeDefinition union) {
            List<Type> members = new ArrayList<>(union.getMemberTypes());
            registry.unionTypeExtensions().getOrDefault(union.getName(), List.of())
                    .forEach(extension -> members.addAll(extension.getMemberTypes()));
            for (Type<?> member : members) {
                types.add(((TypeName) member).getName());
            }
            return types;
        }
        for (ObjectTypeDefinition object : registry.getTypes(ObjectTypeDefinition.class)) {
            List<Type> interfaces = new ArrayList<>(object.getImplements());
            registry.objectTypeExtensions().getOrDefault(object.getName(), List.of())
                    .forEach(extension -> interfaces.addAll(extension.getImplements()));
            if (interfaces.stream().anyMatch(iface -> ((TypeName) iface).getName().equals(abstractType.getName()))) {
                types.add(object.getName());
            }
        }
        return types;
    }
}
