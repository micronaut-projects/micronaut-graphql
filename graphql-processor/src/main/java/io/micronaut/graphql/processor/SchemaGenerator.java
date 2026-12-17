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
import graphql.language.AstPrinter;
import graphql.language.Definition;
import graphql.language.DirectiveDefinition;
import graphql.language.ObjectTypeDefinition;
import graphql.language.Value;
import graphql.parser.InvalidSyntaxException;
import graphql.parser.Parser;
import graphql.schema.idl.SchemaParser;
import graphql.schema.idl.TypeDefinitionRegistry;
import graphql.schema.idl.errors.SchemaProblem;
import io.micronaut.core.annotation.AnnotationValue;
import io.micronaut.graphql.annotation.Argument;
import io.micronaut.graphql.annotation.GraphQLDirectiveDefinition;
import io.micronaut.graphql.annotation.GraphQLId;
import io.micronaut.graphql.annotation.GraphQLName;
import io.micronaut.graphql.annotation.GraphQLScalar;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.Element;
import io.micronaut.inject.ast.ElementQuery;
import io.micronaut.inject.ast.EnumConstantElement;
import io.micronaut.inject.ast.EnumElement;
import io.micronaut.inject.ast.MethodElement;
import io.micronaut.inject.ast.ParameterElement;
import io.micronaut.inject.ast.PrimitiveElement;
import io.micronaut.inject.ast.PropertyElement;
import io.micronaut.inject.ast.WildcardElement;
import io.micronaut.inject.visitor.VisitorContext;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import static java.util.Map.entry;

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
 *     {@code Time}, {@code LocalDateTime} and {@code DateTime}.</li>
 *     <li>A value is nullable unless it is primitive or annotated non-null ({@code @NonNull},
 *     {@code @NotNull} or {@code @Nonnull}, of any package).</li>
 * </ul>
 *
 * @since 6.0.0
 */
final class SchemaGenerator {

    static final String CONNECTION = "io.micronaut.graphql.pagination.Connection";
    static final String PAGE_INFO = "io.micronaut.graphql.pagination.PageInfo";

    private static final String CONTINUATION = "kotlin.coroutines.Continuation";

    private static final Map<String, String> SCALARS = Map.ofEntries(
            entry("java.lang.String", "String"),
            entry("java.lang.CharSequence", "String"),
            entry("char", "String"),
            entry("java.lang.Character", "String"),
            entry("int", "Int"),
            entry("java.lang.Integer", "Int"),
            entry("short", "Int"),
            entry("java.lang.Short", "Int"),
            entry("byte", "Int"),
            entry("java.lang.Byte", "Int"),
            entry("float", "Float"),
            entry("java.lang.Float", "Float"),
            entry("double", "Float"),
            entry("java.lang.Double", "Float"),
            entry("boolean", "Boolean"),
            entry("java.lang.Boolean", "Boolean"),
            entry("java.util.UUID", "ID"),
            entry("long", "Long"),
            entry("java.lang.Long", "Long"),
            entry("java.math.BigInteger", "BigInteger"),
            entry("java.math.BigDecimal", "BigDecimal"),
            entry("java.time.LocalDate", "Date"),
            entry("java.time.LocalTime", "Time"),
            entry("java.time.LocalDateTime", "LocalDateTime"),
            entry("java.time.OffsetDateTime", "DateTime"),
            entry("java.time.ZonedDateTime", "DateTime"),
            entry("java.time.Instant", "DateTime"),
            entry(JavaTypes.OPTIONAL_INT, "Int"),
            entry(JavaTypes.OPTIONAL_LONG, "Long"),
            entry(JavaTypes.OPTIONAL_DOUBLE, "Float"));

    private static final Set<String> BUILT_IN_SCALARS = Set.of("String", "Int", "Float", "Boolean", "ID");

    /**
     * The fields of the {@code PageInfo} type, by their types.
     */
    private static final Map<String, String> PAGE_INFO_FIELDS = pageInfoFields();

    private final VisitorContext context;
    private final List<ResolverBinding> bindings;
    private final Map<String, String> configuredScalars;
    private final List<ClassElement> apis;
    private final Set<String> externalDirectives = new HashSet<>();
    private final Element fallback;
    private final Set<String> externalTypes = new HashSet<>();
    /**
     * The fields the SDL of the classpath declares, by type, which a local resolver binds to
     * rather than declares again.
     */
    private final Map<String, Set<String>> externalFields = new HashMap<>();
    private final Map<String, Set<String>> externalInterfaces = new TreeMap<>();
    private final Map<String, String> rootTypes = new LinkedHashMap<>(Map.of(
            "query", "Query", "mutation", "Mutation", "subscription", "Subscription"));
    /**
     * The operations whose root type this module adds to a dependency's explicit schema
     * definition, which an {@code extend schema} definition then names.
     */
    private final Set<String> addedOperations = new HashSet<>();
    private final Map<String, String> owners = new HashMap<>();
    private final Map<String, Map<String, ResolverBinding>> fieldBindings = new TreeMap<>();
    private final Map<String, String> definitions = new TreeMap<>();
    private final Map<String, ObjectType> objects = new TreeMap<>();
    private final Map<String, String> customScalars = new TreeMap<>();
    private final Descriptions descriptions;
    private boolean failed;

    SchemaGenerator(VisitorContext context, List<ResolverBinding> bindings, SchemaFiles files, Element fallback) {
        this(context, bindings, files, Map.of(), List.of(), new Descriptions(context, true), fallback);
    }

    /**
     * @param context           the visitor context
     * @param bindings          the resolver methods of the module
     * @param files             the SDL files of the classpath, which the generated schema extends
     * @param configuredScalars custom scalar mappings from build options
     * @param apis              the {@link io.micronaut.graphql.annotation.GraphQLApi} classes of the module,
     *                          whose {@link GraphQLDirectiveDefinition} annotations define directives
     * @param descriptions      the descriptions of the types, fields, arguments and enum values
     * @param fallback          the element to report errors on that no Java element causes
     */
    SchemaGenerator(VisitorContext context, List<ResolverBinding> bindings, SchemaFiles files,
                    Map<String, String> configuredScalars, List<ClassElement> apis, Descriptions descriptions, Element fallback) {
        this.context = context;
        this.descriptions = descriptions;
        this.bindings = bindings;
        this.apis = apis;
        this.configuredScalars = configuredScalars;
        this.fallback = fallback;
        TypeDefinitionRegistry external = new TypeDefinitionRegistry();
        SchemaParser parser = new SchemaParser();
        for (SchemaFiles.Fragment fragment : files.externalFiles()) {
            try {
                external.merge(parser.parse(fragment.content()));
            } catch (SchemaProblem e) {
                // reported by the schema validator
            }
        }
        externalTypes.addAll(external.types().keySet());
        externalTypes.addAll(external.scalars().keySet());
        externalDirectives.addAll(external.getDirectiveDefinitions().keySet());
        external.types().values().forEach(type -> {
            if (type instanceof ObjectTypeDefinition object) {
                object.getFieldDefinitions().forEach(field -> externalFields.computeIfAbsent(object.getName(), n -> new HashSet<>()).add(field.getName()));
            }
        });
        external.objectTypeExtensions().forEach((name, extensions) -> extensions.forEach(extension ->
                extension.getFieldDefinitions().forEach(field -> externalFields.computeIfAbsent(name, n -> new HashSet<>()).add(field.getName()))));
        Map<String, String> externalRoots = SchemaValidator.rootTypes(external);
        rootTypes.putAll(externalRoots);
        if (external.schemaDefinition().isPresent()) {
            for (String operation : List.of("query", "mutation", "subscription")) {
                if (!externalRoots.containsKey(operation)) {
                    addedOperations.add(operation);
                }
            }
        }
        for (String root : rootTypes.values()) {
            owners.put(root, "the root type " + root);
        }
    }

    /**
     * @return the SDL of the schema, empty if this module adds nothing to the schema of its
     * dependencies, or {@code null} if a type could not be mapped, which has then been reported
     */
    @Nullable String generate() {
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
        if (!roots.containsKey(ResolverBinding.Kind.QUERY) && !externalTypes.contains(rootTypes.get("query"))) {
            fail("A schema needs a query type, but no @Query method was found. Add a @Query method to a @GraphQLApi bean,"
                    + " or add SDL files under src/main/resources/graphql", fallback);
            return null;
        }
        StringBuilder sdl = new StringBuilder();
        directiveDefinitions().values().forEach(definition -> sdl.append(definition).append("\n\n"));
        for (ResolverBinding.Kind kind : List.of(ResolverBinding.Kind.QUERY, ResolverBinding.Kind.MUTATION, ResolverBinding.Kind.SUBSCRIPTION)) {
            Map<String, ResolverBinding> fields = roots.get(kind);
            if (fields == null) {
                continue;
            }
            String typeName = rootTypes.get(kind.operation());
            List<String> lines = new ArrayList<>();
            for (ResolverBinding binding : fields.values()) {
                if (isExternalField(typeName, binding)) {
                    continue;
                }
                String field = bindingField(typeName, binding);
                if (field != null) {
                    lines.add(field);
                }
            }
            if (!externalTypes.contains(typeName)) {
                sdl.append("type ").append(typeName).append(" {\n");
                lines.forEach(line -> sdl.append(line).append('\n'));
                sdl.append("}\n\n");
            } else if (!lines.isEmpty()) {
                sdl.append("extend type ").append(typeName).append(" {\n");
                lines.forEach(line -> sdl.append(line).append('\n'));
                sdl.append("}\n\n");
            }
            // the type may be new, or an ordinary object of a dependency that becomes a root
            if (addedOperations.contains(kind.operation())) {
                sdl.append("extend schema {\n  ").append(kind.operation()).append(": ").append(typeName).append("\n}\n\n");
            }
        }
        for (Map.Entry<String, Map<String, ResolverBinding>> entry : fieldBindings.entrySet()) {
            String typeName = entry.getKey();
            if (externalTypes.contains(typeName)) {
                // a local query may already have reached the type, which it does not define
                extendExternal(typeName, entry.getValue().values());
            } else if (owners.containsKey(typeName)) {
                continue;
            } else {
                ResolverBinding first = entry.getValue().values().iterator().next();
                if (first.sourceType() != null) {
                    objectType(first.sourceType(), first.method(), "The @Source of " + describe(first.method()));
                }
            }
        }
        for (Map.Entry<String, String> scalar : customScalars.entrySet()) {
            if (!externalTypes.contains(scalar.getKey())) {
                definitions.put(scalar.getKey(), "scalar " + scalar.getKey() + scalar.getValue() + "\n");
            }
        }
        for (Map.Entry<String, Set<String>> ext : externalInterfaces.entrySet()) {
            String typeName = ext.getKey();
            String impls = String.join(" & ", ext.getValue());
            String existing = definitions.get(typeName);
            if (existing != null && existing.startsWith("extend type " + typeName + " {")) {
                definitions.put(typeName, existing.replaceFirst("extend type " + java.util.regex.Matcher.quoteReplacement(typeName) + " \\{",
                        "extend type " + java.util.regex.Matcher.quoteReplacement(typeName) + " implements " + java.util.regex.Matcher.quoteReplacement(impls) + " {"));
            } else {
                definitions.put(typeName, "extend type " + typeName + " implements " + impls + "\n");
            }
        }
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
     * @return the SDL of the directives that the {@link GraphQLDirectiveDefinition} annotations of
     * the module's classes define, by name
     */
    private Map<String, String> directiveDefinitions() {
        Map<String, String> definitions = new TreeMap<>();
        Map<String, ClassElement> definers = new HashMap<>();
        for (ClassElement api : apis) {
            for (AnnotationValue<GraphQLDirectiveDefinition> annotation : api.getAnnotationValuesByType(GraphQLDirectiveDefinition.class)) {
                String text = annotation.stringValue().orElse("").strip();
                List<Definition> parsed;
                try {
                    parsed = Parser.parse(text).getDefinitions();
                } catch (InvalidSyntaxException e) {
                    parsed = List.of();
                }
                if (parsed.size() != 1 || !(parsed.get(0) instanceof DirectiveDefinition directive)) {
                    fail("The @GraphQLDirectiveDefinition '" + text + "' of " + api.getName() + " is not a directive definition"
                            + " of the GraphQL SDL, such as 'directive @audited on FIELD_DEFINITION'", api);
                    continue;
                }
                String name = directive.getName();
                if (Directives.isBuiltInDirective(name)) {
                    fail("The directive @" + name + " that " + api.getName() + " defines is a directive of the GraphQL"
                            + " specification, which every schema defines", api);
                } else if (externalDirectives.contains(name)) {
                    fail("The directive @" + name + " is already defined by a dependency, and " + api.getName()
                            + " defines it again. Remove its @GraphQLDirectiveDefinition", api);
                } else if (definers.containsKey(name)) {
                    fail("The directive @" + name + " is defined by both " + definers.get(name).getName() + " and "
                            + api.getName() + ". Define it once", api);
                } else {
                    definers.put(name, api);
                    definitions.put(name, text);
                }
            }
        }
        return definitions;
    }

    private void extendExternal(String typeName, Iterable<ResolverBinding> fields) {
        StringBuilder sdl = new StringBuilder("extend type ").append(typeName).append(" {\n");
        boolean extended = false;
        for (ResolverBinding binding : fields) {
            if (isExternalField(typeName, binding)) {
                continue;
            }
            String field = bindingField(typeName, binding);
            if (field != null) {
                sdl.append(field).append('\n');
                extended = true;
            }
        }
        if (extended) {
            definitions.put(typeName, sdl.append("}\n").toString());
        }
        owners.putIfAbsent(typeName, "the type " + typeName + " of a dependency");
    }

    /**
     * A field the SDL of a dependency declares: its resolver is validated against that
     * declaration, which is not declared again.
     */
    private boolean isExternalField(String typeName, ResolverBinding binding) {
        if (!externalFields.getOrDefault(typeName, Set.of()).contains(binding.fieldName())) {
            return false;
        }
        for (ResolverBinding.ArgumentBinding argument : binding.arguments()) {
            if (defaultValue(argument.parameter()) != null) {
                fail("The field " + typeName + "." + binding.fieldName() + " is declared in the schema of a dependency, which gives"
                        + " the defaults of its arguments: a default value of @Argument applies only to a field this module"
                        + " generates", argument.parameter());
            }
        }
        return true;
    }

    private static @Nullable String defaultValue(ParameterElement parameter) {
        return parameter.stringValue(Argument.class, "defaultValue").filter(s -> !s.isBlank()).orElse(null);
    }

    /**
     * Parses a default value as one constant GraphQL value, without variables or anything after
     * it, and prints it again, so that nothing but the value reaches the schema.
     *
     * @return the value as SDL, or {@code null} if it is not one constant GraphQL value, which
     * has then been reported
     */
    private @Nullable String parseDefaultValue(String value, ParameterElement parameter, String what) {
        Value<?> parsed;
        try {
            parsed = new Parser().parseValue(value);
        } catch (RuntimeException e) {
            fail("The default value of " + what + " is not a GraphQL value: " + value, parameter);
            return null;
        }
        return AstPrinter.printAst(parsed);
    }

    private @Nullable String bindingField(String typeName, ResolverBinding binding) {
        MethodElement method = binding.method();
        String what = "The field " + typeName + "." + binding.fieldName();
        ClassElement type = method.getGenericReturnType();
        boolean nullMarked = JavaTypes.isNullMarked(method);
        boolean nonNull;
        if (method.isSuspend()) {
            type = suspendResult(method);
            nonNull = !JavaTypes.isNullableSuspendResult(method, type) && (JavaTypes.isNonNullType(type) || nullMarked);
        } else {
            nonNull = !JavaTypes.isNullable(method, type)
                    && (type.isPrimitive() && !type.isArray() || JavaTypes.isNonNull(method, type));
        }
        if (binding.kind() == ResolverBinding.Kind.SUBSCRIPTION) {
            type = JavaTypes.elementType(type);
            nonNull = !JavaTypes.isNullableType(type) && (JavaTypes.isNonNullType(type) || nullMarked);
        }
        if (JavaTypes.isSingle(type)) {
            type = GraphQLApiVisitor.unwrapSingle(type);
            // a stage declared non-null can still complete with null
            nonNull = !JavaTypes.isNullableType(type) && (nonNull || JavaTypes.isNonNullType(type));
        }
        if (binding.batched()) {
            List<ClassElement> arguments = JavaTypes.typeArguments(type);
            type = JavaTypes.isMap(type) ? arguments.size() > 1 ? arguments.get(1) : ClassElement.of(Object.class) : JavaTypes.elementType(type);
            nonNull = !JavaTypes.isNullableType(type) && (JavaTypes.isNonNullType(type) || nullMarked);
        }
        if (type.getName().equals("void") || type.getName().equals("java.lang.Void") || type.getName().equals("kotlin.Unit")) {
            fail(what + " has no value: its resolver returns " + type.getName(), method);
            return null;
        }
        String ref = outputRef(type, nonNull, isId(method, type), customScalarName(method, type), method, what);
        if (ref == null) {
            return null;
        }
        return SchemaFormatting.description(descriptions.of(method), "  ") + "  " + binding.fieldName() + arguments(typeName, binding) + ": " + ref
                + deprecated(method) + SchemaFormatting.directives(method);
    }

    /**
     * The Java signature of a suspend function returns {@code Object}, and takes a
     * {@code Continuation} of the declared result as its last parameter.
     */
    private static ClassElement suspendResult(MethodElement method) {
        ParameterElement[] parameters = method.getParameters();
        if (parameters.length > 0 && parameters[parameters.length - 1].getType().getName().equals(CONTINUATION)) {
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
                // a constant GraphQL value, whose type the schema validator checks with the rest of the schema
                String defaultValue = defaultValue(parameter);
                String printed = "";
                if (defaultValue != null) {
                    String parsed = parseDefaultValue(defaultValue, parameter, "the argument " + argument.name() + " of "
                            + typeName + "." + binding.fieldName());
                    if (parsed == null) {
                        continue;
                    }
                    printed = " = " + parsed;
                }
                arguments.add(SchemaFormatting.inlineDescription(descriptions.ofArgument(parameter, binding.method())) + argument.name()
                        + ": " + ref + printed
                        + deprecated(parameter) + SchemaFormatting.directives(parameter));
            }
        }
        return "(" + String.join(", ", arguments) + ")";
    }

    private @Nullable String outputRef(ClassElement declared, boolean nonNull, boolean id,
                                       @Nullable String scalarOverride, Element at, String what) {
        ClassElement type = declared;
        boolean required = nonNull;
        if (type.getName().equals(JavaTypes.OPTIONAL)) {
            type = JavaTypes.elementType(type);
            required = false;
            id = id || type.getTypeAnnotationMetadata().hasAnnotation(GraphQLId.class);
            if (scalarOverride == null) {
                scalarOverride = customScalarName(null, type);
            }
        } else if (type.getName().equals(JavaTypes.OPTIONAL_INT)) {
            type = PrimitiveElement.INT;
            required = false;
        } else if (type.getName().equals(JavaTypes.OPTIONAL_LONG)) {
            type = PrimitiveElement.LONG;
            required = false;
        } else if (type.getName().equals(JavaTypes.OPTIONAL_DOUBLE)) {
            type = PrimitiveElement.DOUBLE;
            required = false;
        }
        String named = outputType(type, id, scalarOverride, at, what);
        return named == null ? null : required ? named + "!" : named;
    }

    private @Nullable String outputType(ClassElement type, boolean id, @Nullable String scalarOverride, Element at, String what) {
        String wholeScalar = collectionScalarName(type);
        if (wholeScalar != null) {
            return customScalar(wholeScalar, type, at, what);
        }
        if (JavaTypes.isCollection(type) || JavaTypes.isMulti(type)) {
            ClassElement element = JavaTypes.elementType(type);
            boolean elementId = id || element.getTypeAnnotationMetadata().hasAnnotation(GraphQLId.class);
            String elementScalar = customScalarName(null, element);
            if (elementScalar == null) {
                elementScalar = scalarOverride;
            }
            String inner = outputType(element, elementId, elementScalar, at, what + " element");
            return inner == null ? null : "[" + inner + (isRequired(element, at) ? "!" : "") + "]";
        }
        if (scalarOverride != null) {
            return customScalar(scalarOverride, type, at, what);
        }
        if (JavaTypes.isMap(type)) {
            fail(what + " is a Map, which has no GraphQL type. Use a class or record", at);
            return null;
        }
        if (JavaTypes.isUntyped(type)) {
            fail(what + " has no GraphQL type: " + type.getName() + " stands for any value. Declare a concrete type", at);
            return null;
        }
        if (id) {
            return "ID";
        }
        if (SCALARS.containsKey(type.getName())) {
            return scalar(type, at, what);
        }
        if (type.isEnum()) {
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

    private @Nullable String customScalar(String scalar, ClassElement type, Element at, String what) {
        if (!BUILT_IN_SCALARS.contains(scalar)) {
            if (claim(scalar, "the scalar " + scalar, at, what) == Claim.CONFLICT) {
                return null;
            }
            customScalars.putIfAbsent(scalar, SchemaFormatting.directives(type));
        }
        return scalar;
    }

    private @Nullable String scalar(ClassElement type, Element at, String what) {
        String scalar = SCALARS.get(type.getName());
        if (!BUILT_IN_SCALARS.contains(scalar)) {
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
            fail(what + " has the type " + type.getName() + ", whose properties are read through bean introspection,"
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
        for (PropertyElement property : type.getBeanProperties()) {
            if (JavaTypes.isIgnoredOutput(property) || property.isWriteOnly()) {
                continue;
            }
            String name = JavaTypes.graphQLName(property, property.getName());
            if (resolved.containsKey(name)) {
                continue;
            }
            ClassElement propertyType = property.getGenericType();
            boolean nonNull = !JavaTypes.isNullable(property, propertyType)
                    && (propertyType.isPrimitive() && !propertyType.isArray() || JavaTypes.isNonNull(property, propertyType));
            String ref = outputRef(propertyType, nonNull, isId(property, propertyType), customScalarName(property, propertyType),
                    property, "The field " + typeName + "." + name);
            if (ref != null) {
                fields.add(SchemaFormatting.description(descriptions.ofProperty(property, type), "  ") + "  " + name + ": " + ref
                        + deprecated(property) + SchemaFormatting.directives(property));
            }
        }
        for (ResolverBinding binding : resolved.values()) {
            String field = bindingField(typeName, binding);
            if (field != null) {
                fields.add(field);
            }
        }
        return fields;
    }

    private @Nullable String abstractType(ClassElement type, Element at, String what) {
        if (!type.isSealed()) {
            fail(what + " has the type " + type.getName() + ", which is not sealed, so the classes that implement it"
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
        List<String> memberNames = new ArrayList<>();
        for (ClassElement member : members) {
            String memberGraphQLName = JavaTypes.graphQLName(member);
            if (externalTypes.contains(memberGraphQLName)) {
                memberNames.add(memberGraphQLName);
                owners.putIfAbsent(memberGraphQLName, "the class " + JavaTypes.describe(member));
                if (!fields.isEmpty()) {
                    externalInterfaces.computeIfAbsent(memberGraphQLName, ignored -> new TreeSet<>()).add(name);
                }
                continue;
            }
            String memberName = objectType(member, type, "The permitted subtype " + member.getName() + " of " + type.getName());
            if (memberName != null) {
                memberNames.add(memberName);
                ObjectType object = objects.get(memberName);
                if (!fields.isEmpty() && object != null) {
                    object.interfaces.add(name);
                }
            }
        }
        if (fields.isEmpty()) {
            definitions.put(name, SchemaFormatting.description(descriptions.of(type), "") + "union " + name
                    + SchemaFormatting.directives(type) + " = " + String.join(" | ", memberNames) + "\n");
        } else {
            definitions.put(name, SchemaFormatting.description(descriptions.of(type), "") + "interface " + name
                    + SchemaFormatting.directives(type) + " {\n" + String.join("\n", fields) + "\n}\n");
        }
        return name;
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
        for (MethodElement method : type.getEnclosedElements(ElementQuery.ALL_METHODS.onlyAbstract().onlyInstance())) {
            String accessor = method.getName();
            if (method.getParameters().length > 0 || method.getReturnType().isVoid() || properties.contains(accessor)
                    || JavaTypes.isIgnoredOutput(method)) {
                continue;
            }
            boolean implemented = members.stream().allMatch(member -> member.getBeanProperties().stream()
                    .anyMatch(property -> property.getName().equals(accessor)));
            if (!implemented) {
                continue;
            }
            properties.add(accessor);
            String name = JavaTypes.graphQLName(method, accessor);
            ClassElement returnType = method.getGenericReturnType();
            boolean nonNull = !JavaTypes.isNullable(method, returnType)
                    && (returnType.isPrimitive() && !returnType.isArray() || JavaTypes.isNonNull(method, returnType));
            String ref = outputRef(returnType, nonNull, isId(method, returnType), customScalarName(method, returnType),
                    method, "The field " + typeName + "." + name);
            if (ref != null) {
                fields.add(SchemaFormatting.description(descriptions.of(method), "  ") + "  " + name + ": " + ref
                        + deprecated(method) + SchemaFormatting.directives(method));
            }
        }
        return fields;
    }

    private @Nullable List<ClassElement> collectConcreteSubtypes(ClassElement root, String what) {
        Map<String, ClassElement> subtypes = new LinkedHashMap<>();
        if (!collectConcreteSubtypes(root, root, what, subtypes)) {
            return null;
        }
        return new ArrayList<>(subtypes.values());
    }

    private boolean collectConcreteSubtypes(ClassElement root, ClassElement current, String what,
                                            Map<String, ClassElement> subtypes) {
        for (ClassElement subtype : current.getPermittedSubclasses()) {
            if (subtype.isInterface() || subtype.isAbstract()) {
                if (!subtype.isSealed()) {
                    fail(what + " permits " + subtype.getName() + ", which is not sealed, so the classes that implement it"
                            + " cannot be known when the application compiles. Make it sealed", root);
                    return false;
                }
                if (!collectConcreteSubtypes(root, subtype, what, subtypes)) {
                    return false;
                }
            } else {
                subtypes.putIfAbsent(subtype.getName(), subtype);
            }
        }
        return true;
    }

    private @Nullable String enumType(ClassElement type, Element at, String what) {
        String name = JavaTypes.graphQLName(type);
        Claim claim = claim(name, "the enum " + type.getName(), at, what);
        if (claim != Claim.NEW) {
            return claim == Claim.EXISTING ? name : null;
        }
        StringBuilder sdl = new StringBuilder(SchemaFormatting.description(descriptions.of(type), ""))
                .append("enum ").append(name).append(SchemaFormatting.directives(type)).append(" {\n");
        if (type instanceof EnumElement enumElement) {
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

    private static Map<String, String> pageInfoFields() {
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("hasNextPage", "Boolean!");
        fields.put("hasPreviousPage", "Boolean!");
        fields.put("startCursor", "String");
        fields.put("endCursor", "String");
        return Collections.unmodifiableMap(fields);
    }

    private @Nullable String connection(ClassElement type, Element at, String what) {
        ClassElement node = type.getFirstTypeArgument().orElse(null);
        if (node == null || JavaTypes.isUntyped(node)) {
            fail(what + " is a Connection without a node type. Declare it as Connection<T> of a concrete type", at);
            return null;
        }
        String nodeName = outputType(node, false, customScalarName(null, node), at, what + " node");
        if (nodeName == null) {
            return null;
        }
        if (nodeName.startsWith("[")) {
            fail(what + " is a Connection of lists, which the connection types cannot express", at);
            return null;
        }
        String connection = nodeName + "Connection";
        String edge = nodeName + "Edge";
        if (claim(connection, "the Connection of " + nodeName, at, what) == Claim.NEW) {
            ObjectType connectionType = new ObjectType(connection, "", "");
            Map<String, ResolverBinding> connectionBindings = fieldBindings.getOrDefault(connection, Map.of());
            connectionType.fields.add(generatedField(connection, "edges", "[" + edge + "!]!", connectionBindings));
            connectionType.fields.add(generatedField(connection, "pageInfo", "PageInfo!", connectionBindings));
            for (ResolverBinding binding : connectionBindings.values()) {
                if (binding.fieldName().equals("edges") || binding.fieldName().equals("pageInfo")) {
                    // the resolver replaces the generated field, which stays declared once
                    continue;
                }
                String field = bindingField(connection, binding);
                if (field != null) {
                    connectionType.fields.add(field);
                }
            }
            objects.put(connection, connectionType);
        }
        if (claim(edge, "the Connection of " + nodeName, at, what) == Claim.NEW) {
            ObjectType edgeType = new ObjectType(edge, "", "");
            Map<String, ResolverBinding> edgeBindings = fieldBindings.getOrDefault(edge, Map.of());
            edgeType.fields.add(generatedField(edge, "node", nodeName + "!", edgeBindings));
            edgeType.fields.add(generatedField(edge, "cursor", "String!", edgeBindings));
            for (ResolverBinding binding : edgeBindings.values()) {
                if (binding.fieldName().equals("node") || binding.fieldName().equals("cursor")) {
                    // the resolver replaces the generated field, which stays declared once
                    continue;
                }
                String field = bindingField(edge, binding);
                if (field != null) {
                    edgeType.fields.add(field);
                }
            }
            objects.put(edge, edgeType);
        }
        if (pageInfo(at, what) == null) {
            return null;
        }
        return connection;
    }

    /**
     * Generates the {@code PageInfo} type once, for the connections and for the resolvers that
     * return the page information itself.
     *
     * @return the name of the type, or {@code null} if another type has that name
     */
    private @Nullable String pageInfo(Element at, String what) {
        Claim claim = claim("PageInfo", "the Connection page information", at, what);
        if (claim == Claim.CONFLICT) {
            return null;
        }
        if (claim == Claim.NEW) {
            // with the fields that @Field methods add to it, as to the other connection types
            ObjectType pageInfo = new ObjectType("PageInfo", "", "");
            Map<String, ResolverBinding> pageInfoBindings = fieldBindings.getOrDefault("PageInfo", Map.of());
            PAGE_INFO_FIELDS.forEach((name, fieldType) -> pageInfo.fields.add(generatedField("PageInfo", name, fieldType, pageInfoBindings)));
            for (ResolverBinding binding : pageInfoBindings.values()) {
                if (PAGE_INFO_FIELDS.containsKey(binding.fieldName())) {
                    // the resolver replaces the generated field, which stays declared once
                    continue;
                }
                String field = bindingField("PageInfo", binding);
                if (field != null) {
                    pageInfo.fields.add(field);
                }
            }
            objects.put("PageInfo", pageInfo);
        }
        return "PageInfo";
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
        MethodElement method = binding.method();
        return SchemaFormatting.description(descriptions.of(method), "  ") + "  " + name + arguments(typeName, binding) + ": " + type
                + deprecated(method) + SchemaFormatting.directives(method);
    }

    private @Nullable String inputRef(ClassElement declared, Element element, String what) {
        ClassElement type = declared;
        boolean id = isId(element, type);
        String scalarOverride = customScalarName(element, type);
        boolean required = !JavaTypes.isNullable(element, type) && (type.isPrimitive() && !type.isArray() || JavaTypes.isNonNull(element, type));
        if (type.getName().equals(JavaTypes.OPTIONAL) || type.getName().equals(JavaTypes.INPUT_VALUE)) {
            type = JavaTypes.elementType(type);
            required = false;
            id = id || type.getTypeAnnotationMetadata().hasAnnotation(GraphQLId.class);
            if (scalarOverride == null) {
                scalarOverride = customScalarName(null, type);
            }
        }
        if (type.getName().equals(JavaTypes.OPTIONAL_INT)) {
            type = PrimitiveElement.INT;
            required = false;
        } else if (type.getName().equals(JavaTypes.OPTIONAL_LONG)) {
            type = PrimitiveElement.LONG;
            required = false;
        } else if (type.getName().equals(JavaTypes.OPTIONAL_DOUBLE)) {
            type = PrimitiveElement.DOUBLE;
            required = false;
        }
        String named = inputType(type, id, scalarOverride, element, what);
        return named == null ? null : required ? named + "!" : named;
    }

    private @Nullable String inputType(ClassElement type, boolean id, @Nullable String scalarOverride, Element at, String what) {
        String wholeScalar = collectionScalarName(type);
        if (wholeScalar != null) {
            return customScalar(wholeScalar, type, at, what);
        }
        if (JavaTypes.isCollection(type)) {
            ClassElement element = JavaTypes.elementType(type);
            boolean elementId = id || element.getTypeAnnotationMetadata().hasAnnotation(GraphQLId.class);
            String elementScalar = customScalarName(null, element);
            if (elementScalar == null) {
                elementScalar = scalarOverride;
            }
            String inner = inputType(element, elementId, elementScalar, at, what + " element");
            return inner == null ? null : "[" + inner + (isRequired(element, at) ? "!" : "") + "]";
        }
        if (scalarOverride != null) {
            return customScalar(scalarOverride, type, at, what);
        }
        if (JavaTypes.isMap(type) || JavaTypes.isUntyped(type)) {
            fail(what + " has the type " + type.getName() + ", which has no GraphQL input type. Use a class or record", at);
            return null;
        }
        boolean scalarType = SCALARS.containsKey(type.getName());
        if (!scalarType && (type.isInterface() || type.isAbstract() || type.getName().equals(CONNECTION) || JavaTypes.isMulti(type))) {
            fail(what + " has the type " + type.getName() + ". An input must be a concrete class or record", at);
            return null;
        }
        if (id) {
            return "ID";
        }
        if (scalarType) {
            return scalar(type, at, what);
        }
        if (type.isEnum()) {
            return enumType(type, at, what);
        }
        return inputObject(type, at, what);
    }

    private @Nullable String inputObject(ClassElement type, Element at, String what) {
        String name = JavaTypes.inputName(type);
        Claim claim = claim(name, "the input class " + JavaTypes.describe(type), at, what);
        if (claim != Claim.NEW) {
            return claim == Claim.EXISTING ? name : null;
        }
        if (!type.hasStereotype(JavaTypes.INTROSPECTED)) {
            fail(what + " has the type " + type.getName() + ", which is built through bean introspection,"
                    + " but it is not annotated with @Introspected or @Serdeable", at);
            return null;
        }
        Map<String, String> fields = new LinkedHashMap<>();
        Set<String> constructedJavaNames = new HashSet<>();
        Map<String, String> parametersByField = new HashMap<>();
        MethodElement constructor = type.getPrimaryConstructor().orElse(null);
        if (constructor != null) {
            for (ParameterElement parameter : constructor.getParameters()) {
                constructedJavaNames.add(parameter.getName());
                if (JavaTypes.isIgnored(type, parameter.getName())) {
                    // the schema validator reports one the input cannot be built without
                    continue;
                }
                String fieldName = JavaTypes.inputName(type, parameter);
                String previous = parametersByField.putIfAbsent(fieldName, parameter.getName());
                if (previous != null) {
                    // the binder would read the one input field for both parameters
                    fail("The input field " + name + "." + fieldName + " is named by both the constructor parameters "
                            + previous + " and " + parameter.getName() + " of " + type.getName()
                            + ". Give one of them another name with @GraphQLName", parameter);
                    continue;
                }
                String ref = inputRef(parameter.getGenericType(), parameter, "The input field " + name + "." + fieldName);
                if (ref != null) {
                    fields.put(fieldName, SchemaFormatting.inlineDescription(descriptions.ofConstructorParameter(parameter, constructor, type))
                            + fieldName + ": " + ref + deprecated(parameter) + SchemaFormatting.directives(parameter));
                }
            }
        }
        Map<String, String> propertiesByField = new HashMap<>();
        for (PropertyElement property : type.getBeanProperties()) {
            if (property.isReadOnly() || constructedJavaNames.contains(property.getName())
                    || JavaTypes.isIgnoredInput(property)) {
                continue;
            }
            String fieldName = JavaTypes.inputName(property, property.getName());
            String parameter = parametersByField.get(fieldName);
            String previous = parameter == null ? propertiesByField.putIfAbsent(fieldName, property.getName()) : null;
            if (parameter != null || previous != null) {
                // the binder would set both from the one input field
                fail("The input field " + name + "." + fieldName + " is named by both the "
                        + (parameter != null ? "constructor parameter " + parameter : "property " + previous)
                        + " and the property " + property.getName() + " of " + type.getName()
                        + ". Give one of them another name with @GraphQLName", property);
                continue;
            }
            String ref = inputRef(property.getGenericType(), property, "The input field " + name + "." + fieldName);
            if (ref != null) {
                fields.put(fieldName, SchemaFormatting.inlineDescription(descriptions.ofProperty(property, type)) + fieldName + ": " + ref
                        + deprecated(property) + SchemaFormatting.directives(property));
            }
        }
        if (fields.isEmpty()) {
            fail(type.getName() + " has no constructor parameters or writable properties, so the input type " + name
                    + " would have no fields", at);
            return null;
        }
        StringBuilder sdl = new StringBuilder(SchemaFormatting.description(descriptions.of(type), ""))
                .append("input ").append(name).append(SchemaFormatting.directives(type)).append(" {\n");
        fields.values().forEach(field -> sdl.append("  ").append(field).append('\n'));
        definitions.put(name, sdl.append("}\n").toString());
        return name;
    }

    private @Nullable String customScalarName(@Nullable Element at, ClassElement type) {
        if (at != null && at.hasAnnotation(GraphQLScalar.class)) {
            return at.stringValue(GraphQLScalar.class).filter(s -> !s.isBlank()).orElse(type.getSimpleName());
        }
        if (type.getTypeAnnotationMetadata().hasAnnotation(GraphQLScalar.class)) {
            return type.getTypeAnnotationMetadata().stringValue(GraphQLScalar.class)
                    .filter(s -> !s.isBlank()).orElse(type.getSimpleName());
        }
        if (type.hasAnnotation(GraphQLScalar.class)) {
            return type.stringValue(GraphQLScalar.class).filter(s -> !s.isBlank()).orElse(type.getSimpleName());
        }
        return configuredScalars.get(type.getName());
    }

    /**
     * The scalar that a collection class maps to as a whole, through the annotation on its
     * declaration or the configured scalars, rather than through its elements: a class such as
     * {@code Coordinates implements Iterable<Double>} mapped to {@code Point} is one value. A
     * {@code @GraphQLScalar} on a use of a collection, as in {@code @GraphQLScalar("Url") List<String>},
     * still maps its elements.
     *
     * @param type a type
     * @return the scalar, or {@code null} when the type is not a collection mapped to one
     */
    private @Nullable String collectionScalarName(ClassElement type) {
        if (type.isArray() || !(JavaTypes.isCollection(type) || JavaTypes.isMulti(type))) {
            return null;
        }
        String configured = configuredScalars.get(type.getName());
        if (configured != null) {
            return configured;
        }
        ClassElement declaration = context.getClassElement(type.getName()).orElse(null);
        if (declaration == null || !declaration.hasDeclaredAnnotation(GraphQLScalar.class)) {
            return null;
        }
        return declaration.stringValue(GraphQLScalar.class).filter(s -> !s.isBlank()).orElse(declaration.getSimpleName());
    }

    private static boolean isId(Element at, ClassElement type) {
        return at.hasAnnotation(GraphQLId.class) || type.getTypeAnnotationMetadata().hasAnnotation(GraphQLId.class);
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
            return externalTypes.contains(name) ? Claim.EXISTING : Claim.NEW;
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
            StringBuilder sdl = new StringBuilder(description).append("type ").append(name);
            if (!interfaces.isEmpty()) {
                sdl.append(" implements ").append(String.join(" & ", interfaces));
            }
            sdl.append(directives).append(" {\n");
            fields.forEach(field -> sdl.append(field).append('\n'));
            return sdl.append("}\n").toString();
        }
    }
}
