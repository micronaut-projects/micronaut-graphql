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

import graphql.Directives;
import graphql.language.Definition;
import graphql.language.DirectiveDefinition;
import graphql.parser.InvalidSyntaxException;
import graphql.parser.Parser;
import io.micronaut.core.annotation.AnnotationValue;
import io.micronaut.graphql.annotation.GraphQLDirectiveDefinition;
import io.micronaut.graphql.annotation.GraphQLId;
import io.micronaut.graphql.annotation.GraphQLIgnore;
import io.micronaut.graphql.annotation.GraphQLName;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.Element;
import io.micronaut.inject.ast.ElementQuery;
import io.micronaut.inject.ast.EnumConstantElement;
import io.micronaut.inject.ast.EnumElement;
import io.micronaut.inject.ast.MethodElement;
import io.micronaut.inject.ast.ParameterElement;
import io.micronaut.inject.ast.PropertyElement;
import io.micronaut.inject.ast.WildcardElement;
import io.micronaut.inject.visitor.VisitorContext;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Derives the schema of a module that has no SDL files from its resolver methods and every Java
 * type reachable from them: the code-first schema. A type that cannot be mapped fails the build,
 * reported on the element that reaches it.
 *
 * <ul>
 *     <li>The {@code @Query}, {@code @Mutation} and {@code @Subscription} methods are the fields of
 *     the root types, and {@code @Field} methods add fields to the type of their source.</li>
 *     <li>A class or record maps to an object type of its readable properties, and to an input
 *     type of its constructor parameters and writable properties, named with an {@code Input}
 *     suffix. Both must be introspected.</li>
 *     <li>An enum maps to an enum type, a sealed type with properties to an interface that its
 *     permitted subtypes implement, and a sealed type without properties to a union of them.</li>
 *     <li>A {@code Connection<T>} maps to the connection, edge and {@code PageInfo} types of the
 *     GraphQL Cursor Connections specification.</li>
 *     <li>Java types the built-in scalars do not cover map to the scalars of
 *     {@code BuiltInScalars}: {@code Long}, {@code BigInteger}, {@code BigDecimal}, {@code Date},
 *     {@code Time}, {@code LocalDateTime} and {@code DateTime}, and a file of a multipart request
 *     to {@code Upload}.</li>
 *     <li>A value is nullable unless it is primitive or annotated non-null ({@code @NonNull},
 *     {@code @NotNull} or {@code @Nonnull}, of any package).</li>
 * </ul>
 *
 * @since 6.0.0
 */
final class SchemaGenerator {

    static final String CONNECTION = "io.micronaut.graphql.pagination.Connection";
    static final String PAGE_INFO = "io.micronaut.graphql.pagination.PageInfo";

    private static final String PAGE_INFO_TYPE = "PageInfo";
    private static final String HAS_THE_TYPE = " has the type ";
    private static final String THE_FIELD = "The field ";
    private static final String AND = " and ";
    private static final String NO_INPUT_TYPE = ", which has no GraphQL input type. Use a class or record";

    /**
     * The fields of the {@code PageInfo} type.
     */
    private static final List<GeneratedField> PAGE_INFO_FIELDS = List.of(
            new GeneratedField("hasNextPage", ScalarTypes.BOOLEAN + "!"),
            new GeneratedField("hasPreviousPage", ScalarTypes.BOOLEAN + "!"),
            new GeneratedField("startCursor", ScalarTypes.STRING),
            new GeneratedField("endCursor", ScalarTypes.STRING));

    /**
     * The types of a resolver method that returns no value.
     */
    private static final Set<String> NO_VALUE = Set.of("void", "java.lang.Void", "kotlin.Unit");

    private final VisitorContext context;
    private final List<ResolverBinding> bindings;
    private final List<ClassElement> apis;
    private final Element fallback;
    /**
     * What the SDL of the classpath defines, which a local resolver binds to rather than defines
     * again.
     */
    private final ExternalSchema external;
    private final ScalarTypes scalars;
    private final Map<String, Set<String>> externalInterfaces = new TreeMap<>();
    private final Map<String, String> owners = new HashMap<>();
    private final Map<String, Map<String, ResolverBinding>> fieldBindings = new TreeMap<>();
    private final Map<String, String> definitions = new TreeMap<>();
    private final Map<String, ObjectType> objects = new TreeMap<>();
    private final Map<String, String> customScalars = new TreeMap<>();
    private final Descriptions descriptions;
    private boolean failed;

    /**
     * @param context           the visitor context
     * @param bindings          the resolver methods of the module
     * @param files             the SDL files of the classpath, which the generated schema extends
     * @param scalars           the scalars that annotations and build options map Java types to
     * @param apis              the {@link io.micronaut.graphql.annotation.GraphQLApi} classes of the module,
     *                          whose {@link GraphQLDirectiveDefinition} annotations define directives
     * @param descriptions      the descriptions of the types, fields, arguments and enum values
     * @param fallback          the element to report errors on that no Java element causes
     */
    SchemaGenerator(VisitorContext context, List<ResolverBinding> bindings, SchemaFiles files,
                    ScalarTypes scalars, List<ClassElement> apis, Descriptions descriptions, Element fallback) {
        this.context = context;
        this.descriptions = descriptions;
        this.bindings = bindings;
        this.apis = apis;
        this.fallback = fallback;
        this.external = new ExternalSchema(files);
        this.scalars = scalars;
        for (String root : external.rootTypes().values()) {
            owners.put(root, "the root type " + root);
        }
    }

    /**
     * @return the SDL of the schema, empty if this module adds nothing to the schema of its
     * dependencies, or {@code null} if a type could not be mapped, which has then been reported
     */
    @Nullable String generate() {
        Map<ResolverBinding.Kind, Map<String, ResolverBinding>> roots = groupBindings();
        if (!roots.containsKey(ResolverBinding.Kind.QUERY)
                && !external.definesType(external.rootTypes().get(ResolverBinding.Kind.QUERY.operation()))) {
            fail("A schema needs a query type, but no @Query method was found. Add a @Query method to a @GraphQLApi bean,"
                    + " or add SDL files under src/main/resources/graphql", fallback);
            return null;
        }
        StringBuilder sdl = new StringBuilder();
        directiveDefinitions().values().forEach(definition -> sdl.append(definition).append("\n\n"));
        roots.forEach((kind, fields) -> rootType(kind, fields.values(), sdl));
        sourceTypes();
        scalarDefinitions();
        interfaceExtensions();
        for (ObjectType object : objects.values()) {
            definitions.put(object.name, object.render());
        }
        definitions.values().forEach(definition -> sdl.append(definition).append('\n'));
        if (failed) {
            return null;
        }
        if (sdl.isEmpty()) {
            // every method resolves a field that a dependency declares
            return "";
        }
        return "# Generated by Micronaut GraphQL from the @GraphQLApi beans of this module.\n\n" + sdl.toString().stripTrailing() + "\n";
    }

    /**
     * Groups the resolver methods by the type of their fields: those of the {@code @Field} methods
     * as the {@link #fieldBindings}.
     *
     * @return the resolver methods of the root types by field name, in the order of the kinds:
     * query, mutation and subscription
     */
    private Map<ResolverBinding.Kind, Map<String, ResolverBinding>> groupBindings() {
        Map<ResolverBinding.Kind, Map<String, ResolverBinding>> roots = new EnumMap<>(ResolverBinding.Kind.class);
        for (ResolverBinding binding : bindings) {
            // the fields of the resolvers in the order of their names, rather than the order the compiler
            // visits the classes in, which can differ between builds, so that the schema is stable
            Map<String, ResolverBinding> fields = binding.kind() == ResolverBinding.Kind.FIELD
                    ? fieldBindings.computeIfAbsent(binding.typeName(), name -> new TreeMap<>())
                    : roots.computeIfAbsent(binding.kind(), kind -> new TreeMap<>());
            // a field resolved twice is reported by the schema validator
            fields.putIfAbsent(binding.fieldName(), binding);
        }
        return roots;
    }

    /**
     * Defines the root type of an operation, or extends that of a dependency.
     */
    private void rootType(ResolverBinding.Kind kind, Iterable<ResolverBinding> bindings, StringBuilder sdl) {
        String typeName = external.rootTypes().get(kind.operation());
        List<String> fields = localFields(typeName, bindings);
        if (!external.definesType(typeName)) {
            sdl.append(SchemaFormatting.block("type " + typeName, fields)).append('\n');
        } else if (!fields.isEmpty()) {
            sdl.append(SchemaFormatting.block(extendType(typeName), fields)).append('\n');
        }
        // the type may be new, or an ordinary object of a dependency that becomes a root
        if (external.isAddedOperation(kind.operation())) {
            sdl.append(SchemaFormatting.block("extend schema", List.of("  " + kind.operation() + ": " + typeName))).append('\n');
        }
    }

    /**
     * Maps the source types of the {@code @Field} methods that no root field reaches, and extends
     * those that a dependency defines.
     */
    private void sourceTypes() {
        for (Map.Entry<String, Map<String, ResolverBinding>> entry : fieldBindings.entrySet()) {
            String typeName = entry.getKey();
            if (external.definesType(typeName)) {
                // a local query may already have reached the type, which it does not define
                extendExternal(typeName, entry.getValue().values());
            } else if (!owners.containsKey(typeName)) {
                ResolverBinding first = entry.getValue().values().iterator().next();
                if (first.sourceType() != null) {
                    objectType(first.sourceType(), first.method(), "The @Source of " + describe(first.method()));
                }
            }
        }
    }

    private void scalarDefinitions() {
        customScalars.forEach((name, directives) -> {
            if (!external.definesType(name)) {
                definitions.put(name, "scalar " + name + directives + "\n");
            }
        });
    }

    /**
     * Extends the object types of the dependencies with the interfaces of this module that they
     * implement, in the extension that adds fields to the type, if there is one.
     */
    private void interfaceExtensions() {
        externalInterfaces.forEach((typeName, interfaces) -> {
            String extension = extendType(typeName);
            String existing = definitions.getOrDefault(typeName, extension + "\n");
            definitions.put(typeName, extension + implementing(interfaces) + existing.substring(extension.length()));
        });
    }

    private static String extendType(String typeName) {
        return "extend type " + typeName;
    }

    private static String implementing(Set<String> interfaces) {
        return " implements " + String.join(" & ", interfaces);
    }

    /**
     * @return the SDL of the directives that the {@link GraphQLDirectiveDefinition} annotations of
     * the module's classes define, by name
     */
    private Map<String, String> directiveDefinitions() {
        Map<String, String> definitions = new TreeMap<>();
        Map<String, ClassElement> definers = new HashMap<>();
        for (ClassElement api : apis) {
            for (AnnotationValue<GraphQLDirectiveDefinition> annotation : api.getAnnotationValuesByType(GraphQLDirectiveDefinition.class)) {
                String text = annotation.stringValue().orElse("").strip();
                DirectiveDefinition directive = directiveDefinition(text);
                if (directive == null) {
                    fail("The @GraphQLDirectiveDefinition '" + text + "' of " + api.getName() + " is not a directive definition"
                            + " of the GraphQL SDL, such as 'directive @audited on FIELD_DEFINITION'", api);
                    continue;
                }
                String name = directive.getName();
                String conflict = directiveConflict(name, api, definers.get(name));
                if (conflict != null) {
                    fail(conflict, api);
                } else {
                    definers.put(name, api);
                    definitions.put(name, text);
                }
            }
        }
        return definitions;
    }

    /**
     * @return the directive that the text defines, or {@code null} if it is not one directive
     * definition
     */
    private static @Nullable DirectiveDefinition directiveDefinition(String text) {
        List<Definition> parsed;
        try {
            parsed = Parser.parse(text).getDefinitions();
        } catch (InvalidSyntaxException e) {
            return null;
        }
        return parsed.size() == 1 && parsed.get(0) instanceof DirectiveDefinition directive ? directive : null;
    }

    /**
     * @param name    the name of a directive that a class of the module defines
     * @param api     the class
     * @param definer the class of the module that already defines the directive, if any
     * @return why the class cannot define the directive, or {@code null} if it can
     */
    private @Nullable String directiveConflict(String name, ClassElement api, @Nullable ClassElement definer) {
        String directive = "The directive @" + name;
        if (Directives.isBuiltInDirective(name)) {
            return directive + " that " + api.getName() + " defines is a directive of the GraphQL"
                    + " specification, which every schema defines";
        }
        if (external.definesDirective(name)) {
            return directive + " is already defined by a dependency, and " + api.getName()
                    + " defines it again. Remove its @GraphQLDirectiveDefinition";
        }
        if (definer != null) {
            return directive + " is defined by both " + definer.getName() + AND
                    + api.getName() + ". Define it once";
        }
        return null;
    }

    private void extendExternal(String typeName, Iterable<ResolverBinding> bindings) {
        List<String> fields = localFields(typeName, bindings);
        if (!fields.isEmpty()) {
            definitions.put(typeName, SchemaFormatting.block(extendType(typeName), fields));
        }
        owners.putIfAbsent(typeName, "the type " + typeName + " of a dependency");
    }

    /**
     * @return the fields that this module adds to a type that a dependency may define
     */
    private List<String> localFields(String typeName, Iterable<ResolverBinding> bindings) {
        List<String> fields = new ArrayList<>();
        for (ResolverBinding binding : bindings) {
            if (isExternalField(typeName, binding)) {
                continue;
            }
            String field = bindingField(typeName, binding);
            if (field != null) {
                fields.add(field);
            }
        }
        return fields;
    }

    /**
     * A field the SDL of a dependency declares: its resolver is validated against that
     * declaration, which is not declared again.
     */
    private boolean isExternalField(String typeName, ResolverBinding binding) {
        return external.declaresField(typeName, binding.fieldName());
    }

    private List<String> bindingFields(String typeName, Iterable<ResolverBinding> bindings) {
        List<String> fields = new ArrayList<>();
        for (ResolverBinding binding : bindings) {
            String field = bindingField(typeName, binding);
            if (field != null) {
                fields.add(field);
            }
        }
        return fields;
    }

    private @Nullable String bindingField(String typeName, ResolverBinding binding) {
        // the annotations of the @GraphQLApi class are not those of the fields of its methods
        MethodElement method = JavaTypes.withoutClassAnnotations(binding.method());
        String what = THE_FIELD + typeName + "." + binding.fieldName();
        ResultType result = resultType(binding);
        ClassElement type = result.type();
        if (NO_VALUE.contains(type.getName())) {
            fail(what + " has no value: its resolver returns " + type.getName(), method);
            return null;
        }
        String ref = outputRef(type, result.nonNull(), method, what);
        if (ref == null) {
            return null;
        }
        return field(binding.fieldName() + arguments(typeName, binding), ref, descriptions.of(method), method);
    }

    /**
     * @return the type of the value that the resolver gives its field: the element of the publisher
     * of a subscription, the value of an async wrapper, or the value of each object of a batched
     * method
     */
    private static ResultType resultType(ResolverBinding binding) {
        MethodElement method = binding.method();
        boolean nullMarked = JavaTypes.isNullMarked(method);
        ResultType result;
        if (method.isSuspend() && !KspSources.isKsp(method)) {
            // the annotations of its Java signature are not those of its result
            ClassElement type = suspendResult(method);
            result = new ResultType(type, !JavaTypes.isNullableSuspendResult(method, type) && (JavaTypes.isNonNullType(type) || nullMarked));
        } else {
            ClassElement type = method.getGenericReturnType();
            // the annotations of its @GraphQLApi class say nothing of its result
            result = new ResultType(type, isNonNull(JavaTypes.withoutClassAnnotations(method), type));
        }
        if (binding.kind() == ResolverBinding.Kind.SUBSCRIPTION) {
            result = ResultType.ofWrapped(JavaTypes.elementType(result.type()), nullMarked);
        }
        if (JavaTypes.isSingle(result.type())) {
            // a stage declared non-null can still complete with null
            result = ResultType.ofWrapped(GraphQLApiVisitor.unwrapSingle(result.type()), result.nonNull());
        }
        if (binding.batched()) {
            result = ResultType.ofWrapped(JavaTypes.batchedValue(result.type()), nullMarked);
        }
        return result;
    }

    /**
     * The Java signature of a suspend function returns {@code Object}, and takes a
     * {@code Continuation} of the declared result as its last parameter.
     */
    private static ClassElement suspendResult(MethodElement method) {
        ParameterElement[] parameters = method.getParameters();
        if (parameters.length > 0 && parameters[parameters.length - 1].getType().getName().equals(JavaTypes.CONTINUATION)) {
            ClassElement argument = parameters[parameters.length - 1].getGenericType().getFirstTypeArgument().orElse(null);
            if (argument instanceof WildcardElement wildcard && !wildcard.getLowerBounds().isEmpty()) {
                return wildcard.getLowerBounds().get(0);
            }
            if (argument != null) {
                return argument;
            }
        }
        return method.getGenericReturnType();
    }

    private String arguments(String typeName, ResolverBinding binding) {
        if (binding.arguments().isEmpty()) {
            return "";
        }
        List<String> arguments = new ArrayList<>();
        for (ResolverBinding.ArgumentBinding argument : binding.arguments()) {
            ParameterElement parameter = argument.parameter();
            String ref = inputRef(parameter.getGenericType(), parameter,
                    "The argument " + argument.name() + " of " + typeName + "." + binding.fieldName());
            if (ref != null) {
                arguments.add(inputValue(argument.name(), ref, descriptions.ofArgument(parameter, binding.method()), parameter));
            }
        }
        return "(" + String.join(", ", arguments) + ")";
    }

    private @Nullable String outputRef(ClassElement declared, boolean nonNull, Element at, String what) {
        TypeUse use = typeUse(declared, nonNull, at, JavaTypes.unwrapOptional(declared));
        return reference(use, outputType(use, at, what));
    }

    private @Nullable String outputType(TypeUse use, Element at, String what) {
        ClassElement type = JavaTypes.withoutWildcard(use.type());
        String wholeScalar = scalars.collectionScalarName(type);
        if (wholeScalar != null) {
            return customScalar(wholeScalar, type, at, what);
        }
        if (JavaTypes.isCollection(type) || JavaTypes.isMulti(type)) {
            ClassElement declaredElement = JavaTypes.elementType(type);
            // an element that can be empty is nullable, and its type is the wrapped one
            TypeUse element = elementUse(use, declaredElement, at, JavaTypes.unwrapOptional(declaredElement));
            return list(reference(element, outputType(element, at, what + " element")));
        }
        if (use.scalar() != null) {
            return customScalar(use.scalar(), type, at, what);
        }
        if (JavaTypes.isMap(type)) {
            fail(what + " is a Map, which has no GraphQL type. Use a class or record", at);
            return null;
        }
        if (JavaTypes.isUnbounded(use.type())) {
            failUntyped(what, use.type(), " has no GraphQL type: " + type.getName() + " stands for any value. Declare a concrete type", at);
            return null;
        }
        if (use.id()) {
            return ScalarTypes.ID;
        }
        String scalar = ScalarTypes.scalarName(type);
        return scalar != null ? scalar(scalar, at, what) : definedType(type, at, what);
    }

    /**
     * @return the enum, object, interface or union type that the schema defines for a class
     */
    private @Nullable String definedType(ClassElement type, Element at, String what) {
        if (isEnum(type)) {
            return enumType(type, at, what);
        }
        if (type.getName().equals(CONNECTION)) {
            return connection(type, at, what);
        }
        if (type.getName().equals(PAGE_INFO)) {
            // the page information of the connections, which a resolver may also return itself
            return pageInfo(at, what);
        }
        if (type.isInterface() || type.isAbstract()) {
            return abstractType(type, at, what);
        }
        return objectType(type, at, what);
    }

    /**
     * @param declared  the type of a field, an argument or an input field
     * @param nonNull   whether it is declared non-null
     * @param at        the element that declares it
     * @param unwrapped the type that it wraps, such as that of an {@code Optional}, or the type itself
     */
    private TypeUse typeUse(ClassElement declared, boolean nonNull, Element at, ClassElement unwrapped) {
        return unwrap(new TypeUse(declared, nonNull, isId(at, declared), scalars.customScalarName(at, declared)), unwrapped);
    }

    /**
     * @param collection the use of the list
     * @param declared   the type of its elements
     * @param at         the element that declares the list
     * @param unwrapped  the type that the elements wrap, or the type of the elements itself
     */
    private TypeUse elementUse(TypeUse collection, ClassElement declared, Element at, ClassElement unwrapped) {
        TypeUse element = unwrap(new TypeUse(declared, isRequired(declared, at), collection.id() || isId(declared),
                scalars.customScalarName(null, declared)), unwrapped);
        // a scalar that an annotation maps the list to is that of its elements
        return element.scalar() != null ? element : new TypeUse(element.type(), element.required(), element.id(), collection.scalar());
    }

    /**
     * @return the use of the type that an optional value wraps, which is nullable, or the use itself
     * if it is not one
     */
    private TypeUse unwrap(TypeUse declared, ClassElement unwrapped) {
        if (unwrapped == declared.type()) {
            return declared;
        }
        String scalar = declared.scalar() != null ? declared.scalar() : scalars.customScalarName(null, unwrapped);
        return new TypeUse(unwrapped, false, declared.id() || isId(unwrapped), scalar);
    }

    private static @Nullable String reference(TypeUse use, @Nullable String type) {
        return type != null && use.required() ? type + "!" : type;
    }

    private static @Nullable String list(@Nullable String element) {
        return element == null ? null : "[" + element + "]";
    }

    private @Nullable String customScalar(String scalar, ClassElement type, Element at, String what) {
        if (!ScalarTypes.isBuiltIn(scalar)) {
            if (claim(scalar, "the scalar " + scalar, at, what) == Claim.CONFLICT) {
                return null;
            }
            customScalars.putIfAbsent(scalar, SchemaFormatting.directives(type));
        }
        return scalar;
    }

    private @Nullable String scalar(String scalar, Element at, String what) {
        if (!ScalarTypes.isBuiltIn(scalar)) {
            if (claim(scalar, "the scalar " + scalar, at, what) == Claim.CONFLICT) {
                return null;
            }
            customScalars.putIfAbsent(scalar, "");
        }
        return scalar;
    }

    private @Nullable String objectType(ClassElement type, Element at, String what) {
        String name = JavaTypes.graphQLName(type);
        Claim claim = claim(name, "the class " + JavaTypes.describe(type), at, what);
        if (claim != Claim.NEW) {
            return claim == Claim.EXISTING ? name : null;
        }
        if (!type.hasStereotype(JavaTypes.INTROSPECTED)) {
            failType(what, type, ", whose properties are read through bean introspection,"
                    + " but it is not annotated with @Introspected or @Serdeable", at);
            return null;
        }
        ObjectType object = new ObjectType(name, SchemaFormatting.description(descriptions.of(type), ""), SchemaFormatting.directives(type));
        objects.put(name, object);
        object.fields.addAll(outputFields(name, type, true));
        if (object.fields.isEmpty()) {
            fail(type.getName() + " has no readable properties and no @Field methods, so the GraphQL type " + name
                    + " would have no fields", at);
            return null;
        }
        return name;
    }

    private List<String> outputFields(String typeName, ClassElement type, boolean withResolvers) {
        Map<String, ResolverBinding> resolved = withResolvers ? fieldBindings.getOrDefault(typeName, Map.of()) : Map.of();
        List<String> fields = new ArrayList<>();
        Map<String, String> byField = new HashMap<>();
        for (PropertyElement property : type.getBeanProperties()) {
            String name = JavaTypes.graphQLName(property, property.getName());
            if (property.hasAnnotation(GraphQLIgnore.class) || property.isWriteOnly() || resolved.containsKey(name)) {
                continue;
            }
            String previous = byField.putIfAbsent(name, property.getName());
            if (previous != null) {
                fail(THE_FIELD + typeName + "." + name + " is named by both properties " + previous + AND
                        + property.getName() + " of " + type.getName() + ". Give one of them another name with @GraphQLName",
                        property);
                continue;
            }
            String field = outputField(typeName, name, property.getGenericType(), descriptions.ofProperty(property, type), property);
            if (field != null) {
                fields.add(field);
            }
        }
        fields.addAll(bindingFields(typeName, resolved.values()));
        return fields;
    }

    /**
     * A field that a property or an accessor of the class of its type gives the value of.
     */
    private @Nullable String outputField(String typeName, String name, ClassElement type, @Nullable String description, Element at) {
        String ref = outputRef(type, isNonNull(at, type), at, THE_FIELD + typeName + "." + name);
        return ref == null ? null : field(name, ref, description, at);
    }

    private @Nullable String abstractType(ClassElement type, Element at, String what) {
        if (!type.isSealed()) {
            failType(what, type, ", which is not sealed, so the classes that implement it"
                    + " cannot be known when the application compiles. Make it sealed, or use a concrete type", at);
            return null;
        }
        String name = JavaTypes.graphQLName(type);
        Claim claim = claim(name, "the sealed type " + type.getName(), at, what);
        if (claim != Claim.NEW) {
            return claim == Claim.EXISTING ? name : null;
        }
        List<ClassElement> members = collectConcreteSubtypes(type, what);
        if (members == null) {
            return null;
        }
        if (members.isEmpty()) {
            fail(type.getName() + " has no concrete permitted subtypes, so the GraphQL type " + name + " would have no members", at);
            return null;
        }
        List<String> fields = outputFields(name, type, false);
        fields.addAll(recordAccessorFields(name, type, members));
        if (fieldBindings.containsKey(name)) {
            fail("The @Field methods of " + name + " resolve fields of an interface or union. Declare them for each of its"
                    + " object types instead", fieldBindings.get(name).values().iterator().next().method());
        }
        List<String> memberNames = memberTypes(type, members);
        String description = SchemaFormatting.description(descriptions.of(type), "");
        String directives = SchemaFormatting.directives(type);
        if (fields.isEmpty()) {
            definitions.put(name, description + "union " + name + directives + " = " + String.join(" | ", memberNames) + "\n");
        } else {
            memberNames.forEach(member -> implement(member, name));
            definitions.put(name, SchemaFormatting.block(description + "interface " + name + directives, fields));
        }
        return name;
    }

    /**
     * @return the object types of the concrete permitted subtypes of a sealed type
     */
    private List<String> memberTypes(ClassElement type, List<ClassElement> members) {
        List<String> memberNames = new ArrayList<>();
        for (ClassElement member : members) {
            String memberGraphQLName = JavaTypes.graphQLName(member);
            if (external.definesType(memberGraphQLName)) {
                memberNames.add(memberGraphQLName);
                owners.putIfAbsent(memberGraphQLName, "the class " + JavaTypes.describe(member));
                continue;
            }
            String memberName = objectType(member, type, "The permitted subtype " + member.getName() + " of " + type.getName());
            if (memberName != null) {
                memberNames.add(memberName);
            }
        }
        return memberNames;
    }

    /**
     * Makes an object type of this module, or of a dependency, implement an interface.
     */
    private void implement(String typeName, String interfaceName) {
        if (external.definesType(typeName)) {
            externalInterfaces.computeIfAbsent(typeName, ignored -> new TreeSet<>()).add(interfaceName);
            return;
        }
        ObjectType object = objects.get(typeName);
        if (object != null) {
            object.interfaces.add(interfaceName);
        }
    }

    /**
     * The fields of the accessors that a sealed interface declares in the style of a record, as
     * {@code String title()}, which are no bean properties, when every class that implements it is
     * a record whose component implements the accessor.
     */
    private List<String> recordAccessorFields(String typeName, ClassElement type, List<ClassElement> members) {
        if (!type.isInterface() || members.stream().anyMatch(member -> !member.isRecord())) {
            return List.of();
        }
        Set<String> properties = new HashSet<>();
        type.getBeanProperties().forEach(property -> properties.add(property.getName()));
        List<String> fields = new ArrayList<>();
        for (MethodElement declared : type.getEnclosedElements(ElementQuery.ALL_METHODS.onlyAbstract().onlyInstance())) {
            // the annotations of the interface are those of its GraphQL type, not of each field
            MethodElement method = JavaTypes.withoutClassAnnotations(declared);
            String accessor = method.getName();
            if (method.getParameters().length > 0 || method.getReturnType().isVoid() || properties.contains(accessor)
                    || method.hasAnnotation(GraphQLIgnore.class)) {
                continue;
            }
            boolean implemented = members.stream().allMatch(member -> member.getBeanProperties().stream()
                    .anyMatch(property -> property.getName().equals(accessor)));
            if (!implemented) {
                continue;
            }
            properties.add(accessor);
            String field = outputField(typeName, JavaTypes.graphQLName(method, accessor), method.getGenericReturnType(),
                    descriptions.of(method), method);
            if (field != null) {
                fields.add(field);
            }
        }
        return fields;
    }

    private @Nullable List<ClassElement> collectConcreteSubtypes(ClassElement root, String what) {
        SealedHierarchy hierarchy = SealedHierarchy.of(root, false);
        if (hierarchy.open().isEmpty()) {
            return hierarchy.concrete();
        }
        fail(what + " permits " + hierarchy.open().get(0).getName() + ", which is not sealed, so the classes that implement it"
                + " cannot be known when the application compiles. Make it sealed", root);
        return null;
    }

    /**
     * @return whether the type is an enum, or a type variable that stands for one, which does not tell it itself
     */
    private static boolean isEnum(ClassElement type) {
        return JavaTypes.resolved(type).isEnum();
    }

    private @Nullable String enumType(ClassElement type, Element at, String what) {
        String name = JavaTypes.graphQLName(type);
        Claim claim = claim(name, "the enum " + type.getName(), at, what);
        if (claim != Claim.NEW) {
            return claim == Claim.EXISTING ? name : null;
        }
        StringBuilder sdl = new StringBuilder(SchemaFormatting.description(descriptions.of(type), ""))
                .append("enum ").append(name).append(SchemaFormatting.directives(type)).append(" {\n");
        // KSP gives an enum that is a type argument, such as that of a list, as an element without the constants
        ClassElement resolved = JavaTypes.resolved(type);
        if (!(resolved instanceof EnumElement)) {
            resolved = context.getClassElement(resolved.getName()).orElse(resolved);
        }
        if (resolved instanceof EnumElement enumElement) {
            for (EnumConstantElement constant : enumElement.elements()) {
                sdl.append(SchemaFormatting.description(descriptions.of(constant), "  ")).append("  ")
                        .append(constant.stringValue(GraphQLName.class).filter(s -> !s.isEmpty()).orElse(constant.getName()))
                        .append(deprecated(constant))
                        .append(SchemaFormatting.directives(constant)).append('\n');
            }
        }
        definitions.put(name, sdl.append("}\n").toString());
        return name;
    }

    private @Nullable String connection(ClassElement type, Element at, String what) {
        ClassElement node = type.getFirstTypeArgument().orElse(null);
        // a wildcard that stands for any value is reported with the node, which names it
        if (node == null || JavaTypes.isUnbounded(node) && JavaTypes.wildcard(node) == null) {
            fail(what + " is a Connection without a node type. Declare it as Connection<T> of a concrete type", at);
            return null;
        }
        String nodeName = outputType(new TypeUse(node, false, false, scalars.customScalarName(null, node)), at, what + " node");
        if (nodeName == null) {
            return null;
        }
        if (nodeName.startsWith("[")) {
            fail(what + " is a Connection of lists, which the connection types cannot express", at);
            return null;
        }
        String connection = nodeName + "Connection";
        String edge = nodeName + "Edge";
        String owner = "the Connection of " + nodeName;
        if (claim(connection, owner, at, what) == Claim.NEW) {
            generatedType(connection, List.of(
                    new GeneratedField("edges", "[" + edge + "!]!"),
                    new GeneratedField("pageInfo", PAGE_INFO_TYPE + "!")));
        }
        if (claim(edge, owner, at, what) == Claim.NEW) {
            generatedType(edge, List.of(
                    new GeneratedField("node", nodeName + "!"),
                    new GeneratedField("cursor", ScalarTypes.STRING + "!")));
        }
        return pageInfo(at, what) == null ? null : connection;
    }

    /**
     * Generates the {@code PageInfo} type once, for the connections and for the resolvers that
     * return the page information itself.
     *
     * @return the name of the type, or {@code null} if another type has that name
     */
    private @Nullable String pageInfo(Element at, String what) {
        Claim claim = claim(PAGE_INFO_TYPE, "the Connection page information", at, what);
        if (claim == Claim.CONFLICT) {
            return null;
        }
        if (claim == Claim.NEW) {
            generatedType(PAGE_INFO_TYPE, PAGE_INFO_FIELDS);
        }
        return PAGE_INFO_TYPE;
    }

    /**
     * Defines one of the Connection types, with the fields that {@code @Field} methods add to it.
     */
    private void generatedType(String typeName, List<GeneratedField> generatedFields) {
        ObjectType type = new ObjectType(typeName, "", "");
        Map<String, ResolverBinding> resolvers = fieldBindings.getOrDefault(typeName, Map.of());
        Map<String, ResolverBinding> added = new TreeMap<>(resolvers);
        for (GeneratedField field : generatedFields) {
            type.fields.add(generatedField(typeName, field.name(), field.type(), resolvers));
            // the resolver replaces the generated field, which stays declared once
            added.remove(field.name());
        }
        type.fields.addAll(bindingFields(typeName, added.values()));
        objects.put(typeName, type);
    }

    /**
     * A field of a generated Connection type, with the type the connection types declare it with,
     * and the description, arguments and directives of the resolver that replaces it, if any.
     */
    private String generatedField(String typeName, String name, String type, Map<String, ResolverBinding> bindings) {
        ResolverBinding binding = bindings.get(name);
        if (binding == null) {
            return "  " + name + ": " + type;
        }
        MethodElement method = JavaTypes.withoutClassAnnotations(binding.method());
        return field(name + arguments(typeName, binding), type, descriptions.of(method), method);
    }

    /**
     * A field that a Java element declares, with its description and directives.
     *
     * @param signature the name of the field, and its arguments
     */
    private String field(String signature, String type, @Nullable String description, Element element) {
        return SchemaFormatting.description(description, "  ") + "  " + signature + ": " + type
                + deprecated(element) + SchemaFormatting.directives(element);
    }

    private @Nullable String inputRef(ClassElement declared, Element element, String what) {
        TypeUse use = typeUse(declared, isNonNull(element, declared), element, JavaTypes.unwrapInput(declared));
        return reference(use, inputType(use, element, what));
    }

    private @Nullable String inputType(TypeUse use, Element at, String what) {
        ClassElement type = JavaTypes.withoutWildcard(use.type());
        String wholeScalar = scalars.collectionScalarName(type);
        if (wholeScalar != null) {
            return customScalar(wholeScalar, type, at, what);
        }
        if (JavaTypes.isCollection(type)) {
            ClassElement declaredElement = JavaTypes.elementType(type);
            // an element can be wrapped as an argument can, such as in a List<InputValue<Integer>>:
            // it is then nullable, and its type is the wrapped one
            TypeUse element = elementUse(use, declaredElement, at, JavaTypes.unwrapInput(declaredElement));
            return list(reference(element, inputType(element, at, what + " element")));
        }
        if (use.scalar() != null) {
            return customScalar(use.scalar(), type, at, what);
        }
        if (JavaTypes.isMap(type)) {
            failType(what, type, NO_INPUT_TYPE, at);
            return null;
        }
        if (JavaTypes.isUnbounded(use.type())) {
            failUntyped(what, use.type(), HAS_THE_TYPE + type.getName() + NO_INPUT_TYPE, at);
            return null;
        }
        String scalar = ScalarTypes.scalarName(type);
        if (scalar == null && (type.isInterface() || type.isAbstract() || type.getName().equals(CONNECTION) || JavaTypes.isMulti(type))) {
            failType(what, type, ". An input must be a concrete class or record", at);
            return null;
        }
        if (use.id()) {
            return ScalarTypes.ID;
        }
        if (scalar != null) {
            return scalar(scalar, at, what);
        }
        return isEnum(type) ? enumType(type, at, what) : inputObject(type, at, what);
    }

    /**
     * An argument or an input field that a Java element declares, with its description and
     * directives.
     */
    private String inputValue(String name, String type, @Nullable String description, Element element) {
        return SchemaFormatting.inlineDescription(description) + name + ": " + type
                + deprecated(element) + SchemaFormatting.directives(element);
    }

    private @Nullable String inputObject(ClassElement type, Element at, String what) {
        String name = type.stringValue(GraphQLName.class)
                .filter(s -> !s.isEmpty())
                .orElseGet(() -> JavaTypes.simpleName(type).endsWith("Input") ? JavaTypes.simpleName(type) : JavaTypes.simpleName(type) + "Input");
        Claim claim = claim(name, "the input class " + JavaTypes.describe(type), at, what);
        if (claim != Claim.NEW) {
            return claim == Claim.EXISTING ? name : null;
        }
        if (!type.hasStereotype(JavaTypes.INTROSPECTED)) {
            failType(what, type, ", which is built through bean introspection,"
                    + " but it is not annotated with @Introspected or @Serdeable", at);
            return null;
        }
        String nameless = ParameterNames.problem(type, context);
        if (nameless != null) {
            fail(nameless, at);
            return null;
        }
        InputFields fields = new InputFields(name, type);
        type.getPrimaryConstructor().ifPresent(fields::addParameters);
        fields.addProperties();
        if (fields.byName.isEmpty()) {
            fail(type.getName() + " has no constructor parameters or writable properties, so the input type " + name
                    + " would have no fields", at);
            return null;
        }
        definitions.put(name, SchemaFormatting.block(SchemaFormatting.description(descriptions.of(type), "")
                + "input " + name + SchemaFormatting.directives(type), fields.byName.values()));
        return name;
    }

    private static boolean isId(Element at, ClassElement type) {
        return at.hasAnnotation(GraphQLId.class) || isId(type);
    }

    private static boolean isId(ClassElement type) {
        return type.getTypeAnnotationMetadata().hasAnnotation(GraphQLId.class);
    }

    /**
     * @return whether an element declares its type non-null, or primitive
     */
    private static boolean isNonNull(Element element, ClassElement type) {
        return !JavaTypes.isNullable(element, type)
                && (type.isPrimitive() && !type.isArray() || JavaTypes.isNonNull(element, type));
    }

    private static boolean isRequired(ClassElement element, Element owner) {
        return !JavaTypes.isNullableType(element)
                && (element.isPrimitive() && !element.isArray()
                || JavaTypes.isNonNullType(element)
                || JavaTypes.isNullMarked(owner));
    }

    /**
     * Claims a GraphQL type name for a Java type.
     *
     * @return whether the name is new, and the type must be defined; already the type's, or
     * defined by a dependency; or another type's, which has been reported
     */
    private Claim claim(String name, String owner, Element at, String what) {
        String previous = owners.putIfAbsent(name, owner);
        if (previous == null) {
            return external.definesType(name) ? Claim.EXISTING : Claim.NEW;
        }
        if (previous.equals(owner)) {
            return Claim.EXISTING;
        }
        fail(what + " maps " + owner + " to the GraphQL type " + name + ", which " + previous
                + " already maps to. Give one of them another name with @GraphQLName"
                + (owner.contains("<") ? ", or use a subclass of the generic class for each type argument" : ""), at);
        return Claim.CONFLICT;
    }

    /**
     * @return the {@code @deprecated} directive of an element, if it is deprecated
     */
    private String deprecated(Element element) {
        return SchemaFormatting.deprecated(element, element.hasAnnotation(Deprecated.class) ? descriptions.deprecation(element) : null);
    }

    /**
     * Reports a use of a type that the schema cannot have.
     *
     * @param problem what is wrong with the type, which follows its name
     */
    private void failType(String what, ClassElement type, String problem, Element at) {
        fail(what + HAS_THE_TYPE + type.getName() + problem, at);
    }

    /**
     * Reports a use of a type that stands for any value.
     *
     * @param declared the type as it is declared, which can be a wildcard
     * @param problem  what is wrong with the type if it is not a wildcard
     */
    private void failUntyped(String what, ClassElement declared, String problem, Element at) {
        WildcardElement wildcard = JavaTypes.wildcard(declared);
        fail(what + (wildcard == null ? problem : HAS_THE_TYPE + JavaTypes.describeWildcard(wildcard)
                + ", which stands for any value. Declare " + JavaTypes.insteadOf(wildcard)), at);
    }

    private void fail(String message, Element at) {
        failed = true;
        context.fail(message, at);
    }

    private static String describe(MethodElement method) {
        return method.getOwningType().getSimpleName() + "." + method.getName();
    }

    /**
     * The outcome of claiming a type name.
     */
    private enum Claim {
        NEW,
        EXISTING,
        CONFLICT
    }

    /**
     * The type of the value that a resolver method gives its field.
     *
     * @param type    the type
     * @param nonNull whether the value is never {@code null}
     */
    private record ResultType(ClassElement type, boolean nonNull) {

        /**
         * @param type             the type of a value that the result of the method wraps
         * @param nonNullByDefault whether the value is non-null where its type does not say
         */
        private static ResultType ofWrapped(ClassElement type, boolean nonNullByDefault) {
            return new ResultType(type, !JavaTypes.isNullableType(type) && (nonNullByDefault || JavaTypes.isNonNullType(type)));
        }
    }

    /**
     * A use of a type by a field, an argument, an input field or a list.
     *
     * @param type     the type, out of the optional value that wraps it
     * @param required whether the use is non-null
     * @param id       whether it is an {@code ID}
     * @param scalar   the custom scalar that the use maps the type to, if any
     */
    private record TypeUse(ClassElement type, boolean required, boolean id, @Nullable String scalar) {
    }

    /**
     * A field that every Connection type of its kind has.
     *
     * @param name the name of the field
     * @param type its GraphQL type
     */
    private record GeneratedField(String name, String type) {
    }

    /**
     * An object type, rendered once every interface it implements is known.
     */
    private static final class ObjectType {

        private final String name;
        private final String description;
        private final String directives;
        private final List<String> fields = new ArrayList<>();
        private final Set<String> interfaces = new TreeSet<>();

        private ObjectType(String name, String description, String directives) {
            this.name = name;
            this.description = description;
            this.directives = directives;
        }

        private String render() {
            String implemented = interfaces.isEmpty() ? "" : implementing(interfaces);
            return SchemaFormatting.block(description + "type " + name + implemented + directives, fields);
        }
    }

    /**
     * The fields of an input type: those of the constructor parameters of its class, and then those
     * of the writable properties that the constructor does not set.
     */
    private final class InputFields {

        private final String typeName;
        private final ClassElement type;
        private final List<PropertyElement> beanProperties;
        private final Map<String, PropertyElement> propertiesByJavaName;
        private final Map<String, String> byName = new LinkedHashMap<>();
        private final Set<String> constructedJavaNames = new HashSet<>();
        private final Map<String, String> parametersByField = new HashMap<>();
        private final Map<String, String> propertiesByField = new HashMap<>();

        private InputFields(String typeName, ClassElement type) {
            this.typeName = typeName;
            this.type = type;
            this.beanProperties = type.getBeanProperties();
            this.propertiesByJavaName = HashMap.newHashMap(beanProperties.size());
            for (PropertyElement property : beanProperties) {
                propertiesByJavaName.putIfAbsent(property.getName(), property);
            }
        }

        private void addParameters(MethodElement constructor) {
            for (ParameterElement parameter : constructor.getParameters()) {
                constructedJavaNames.add(parameter.getName());
                PropertyElement property = propertiesByJavaName.get(parameter.getName());
                if (parameter.hasAnnotation(GraphQLIgnore.class)
                        || property != null && property.hasAnnotation(GraphQLIgnore.class)) {
                    // the schema validator reports one the input cannot be built without
                    continue;
                }
                String fieldName = parameter.stringValue(GraphQLName.class).filter(s -> !s.isEmpty())
                        .or(() -> property == null ? Optional.empty()
                                : property.stringValue(GraphQLName.class).filter(s -> !s.isEmpty()))
                        .orElse(parameter.getName());
                String previous = parametersByField.putIfAbsent(fieldName, parameter.getName());
                if (previous == null) {
                    add(fieldName, parameter.getGenericType(), descriptions.ofConstructorParameter(parameter, constructor, type), parameter);
                } else {
                    // the binder would read the one input field for both parameters
                    failNamedTwice(fieldName, "constructor parameters " + previous + AND + parameter.getName(), parameter);
                }
            }
        }

        private void addProperties() {
            for (PropertyElement property : beanProperties) {
                if (property.isReadOnly() || constructedJavaNames.contains(property.getName())
                        || property.hasAnnotation(GraphQLIgnore.class)) {
                    continue;
                }
                String fieldName = JavaTypes.graphQLName(property, property.getName());
                String previous = claimField(fieldName, property);
                if (previous == null) {
                    add(fieldName, property.getGenericType(), descriptions.ofProperty(property, type), property);
                } else {
                    // the binder would set both from the one input field
                    failNamedTwice(fieldName, previous + " and the property " + property.getName(), property);
                }
            }
        }

        /**
         * Claims a field name for a property.
         *
         * @return the constructor parameter or the other property that already has the name, if any
         */
        private @Nullable String claimField(String fieldName, PropertyElement property) {
            String parameter = parametersByField.get(fieldName);
            if (parameter != null) {
                return "constructor parameter " + parameter;
            }
            String previous = propertiesByField.putIfAbsent(fieldName, property.getName());
            return previous == null ? null : "property " + previous;
        }

        private void add(String fieldName, ClassElement fieldType, @Nullable String description, Element element) {
            String ref = inputRef(fieldType, element, what(fieldName));
            if (ref != null) {
                byName.put(fieldName, "  " + inputValue(fieldName, ref, description, element));
            }
        }

        private void failNamedTwice(String fieldName, String both, Element at) {
            fail(what(fieldName) + " is named by both the " + both + " of " + type.getName()
                    + ". Give one of them another name with @GraphQLName", at);
        }

        private String what(String fieldName) {
            return "The input field " + typeName + "." + fieldName;
        }
    }
}
