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
import io.micronaut.graphql.annotation.GraphQLName;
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
import java.util.TreeMap;
import java.util.stream.Stream;

/**
 * Finds the object types of the schema that the values of its interfaces and unions can have, and
 * the Java classes of such values, as the runtime resolves them, and records the object types that
 * each class is bound to.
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
    /**
     * The object types that a value of each interface or union can have, found once, which the
     * schema alone decides, so that copies share them.
     */
    private final Map<String, Set<String>> possibleTypes;
    /**
     * The classes of each package that {@link GraphQLName} renames, found once, as for
     * {@link #possibleTypes}.
     */
    private final Map<String, List<ClassElement>> renamed;
    /**
     * The object types that each class is bound to, by binary class name.
     */
    private final Map<String, ObjectBinding> objectBindings;

    /**
     * @param context  the visitor context
     * @param registry the types of the schema
     */
    ObjectTypes(VisitorContext context, TypeDefinitionRegistry registry) {
        this(context, registry, new HashMap<>(), new HashMap<>(), new TreeMap<>());
    }

    private ObjectTypes(VisitorContext context, TypeDefinitionRegistry registry, Map<String, Set<String>> possibleTypes,
                        Map<String, List<ClassElement>> renamed, Map<String, ObjectBinding> objectBindings) {
        this.context = context;
        this.registry = registry;
        this.possibleTypes = possibleTypes;
        this.renamed = renamed;
        this.objectBindings = objectBindings;
    }

    /**
     * @return a copy with what has been recorded so far, for checks that may be undone
     */
    ObjectTypes copy() {
        return new ObjectTypes(context, registry, possibleTypes, renamed, new TreeMap<>(objectBindings));
    }

    /**
     * Records that a class is bound to an object type of the schema, unless the class belongs to
     * the platform or to a language runtime.
     *
     * @param typeName the object type
     * @param type     the class
     */
    void bind(String typeName, ClassElement type) {
        if (!isPlatformType(type)) {
            ObjectBinding binding = objectBindings.get(type.getName());
            objectBindings.put(type.getName(), binding != null ? binding.with(typeName) : new ObjectBinding(objectType(type),
                    !type.getDeclaredGenericPlaceholders().isEmpty(), Set.of(typeName)));
        }
    }

    /**
     * The object type of each class that the schema's object types are bound to, which the runtime
     * resolves a value of the class to without reading the class. A class is listed with the type
     * that the runtime would resolve it to from the names of the class, its superclasses and their
     * interfaces, when the class is bound to that type, and else with the one type it is bound to.
     * It is not listed when its names resolve it to a type it is not bound to, or when it is bound
     * to several types, as a generic class, such as that of a connection, can be: the runtime then
     * resolves it as it does a class of no module.
     *
     * @return the object type of each class, by binary class name
     */
    Map<String, String> typeNames() {
        Map<String, String> names = new TreeMap<>();
        objectBindings.forEach((className, binding) -> {
            String resolved = binding.resolved();
            if (resolved != null) {
                if (binding.types().contains(resolved)) {
                    names.put(className, resolved);
                }
            } else if (binding.types().size() == 1 && !binding.generic()) {
                names.put(className, binding.types().iterator().next());
            }
        });
        return names;
    }

    /**
     * @param type          the Java type of a field of an interface or union type
     * @param possibleTypes the object types that a value of the field can have
     * @return the Java types that the values of the field can have: the type itself if it is
     * concrete, the permitted subtypes of a sealed type, and the classes of the type's package
     * named after its possible types, or renamed to one with {@link GraphQLName}
     */
    Collection<ClassElement> implementations(ClassElement type, Set<String> possibleTypes) {
        Map<String, ClassElement> implementations = new LinkedHashMap<>();
        addClasses(type, implementations);
        if (!type.isSealed() && JavaTypes.isAbstract(type)) {
            for (String possibleType : possibleTypes) {
                context.getClassElement(type.getPackageName() + "." + possibleType)
                        .filter(candidate -> candidate.isAssignable(type))
                        .ifPresent(candidate -> addClasses(candidate, implementations));
            }
            for (ClassElement candidate : renamedClasses(type.getPackageName())) {
                if (possibleTypes.contains(JavaTypes.graphQLName(candidate)) && candidate.isAssignable(type)) {
                    addClasses(candidate, implementations);
                }
            }
        }
        return implementations.values();
    }

    private List<ClassElement> renamedClasses(String packageName) {
        // Groovy finds the classes of the subpackages, too
        return renamed.computeIfAbsent(packageName,
                name -> Stream.of(context.getClassElements(name, GraphQLName.class.getName()))
                        .filter(candidate -> candidate.getPackageName().equals(name))
                        .toList());
    }

    private static void addClasses(ClassElement type, Map<String, ClassElement> implementations) {
        // the classes that an enum permits are those of its constants, which are values of the enum
        if (type.isSealed() && !type.isEnum()) {
            SealedHierarchy.of(type, true).concrete().forEach(subtype -> implementations.putIfAbsent(subtype.getName(), subtype));
        }
        if (!JavaTypes.isAbstract(type)) {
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

    /**
     * The object types a class is bound to.
     *
     * @param resolved the object type that the runtime resolves a value of the class to from its
     *                 names, if any
     * @param generic  whether the class declares type parameters
     * @param types    the object types it is bound to, which are not modified, as copies share them
     */
    private record ObjectBinding(@Nullable String resolved, boolean generic, Set<String> types) {

        ObjectBinding with(String typeName) {
            Set<String> added = new HashSet<>(types);
            added.add(typeName);
            return new ObjectBinding(resolved, generic, Set.copyOf(added));
        }
    }
}
