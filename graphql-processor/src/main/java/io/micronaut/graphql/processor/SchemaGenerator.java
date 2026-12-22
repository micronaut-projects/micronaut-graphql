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
import graphql.language.Description;
import graphql.language.Directive;
import graphql.language.DirectiveDefinition;
import graphql.language.Document;
import graphql.language.EnumTypeDefinition;
import graphql.language.EnumValueDefinition;
import graphql.language.FieldDefinition;
import graphql.language.InputObjectTypeDefinition;
import graphql.language.InputValueDefinition;
import graphql.language.InterfaceTypeDefinition;
import graphql.language.ListType;
import graphql.language.NonNullType;
import graphql.language.ObjectTypeDefinition;
import graphql.language.ObjectTypeExtensionDefinition;
import graphql.language.OperationTypeDefinition;
import graphql.language.SDLDefinition;
import graphql.language.ScalarTypeDefinition;
import graphql.language.SchemaExtensionDefinition;
import graphql.language.Type;
import graphql.language.TypeName;
import graphql.language.UnionTypeDefinition;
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
 * reported on the element that reaches it. The schema is built as the syntax tree of GraphQL Java
 * and printed by it, so that descriptions are escaped and default values are written as the values
 * they were parsed to. Names are written as they are: the validation of the generated schema rejects
 * an invalid one.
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
            // where a primitive optional is not unwrapped, such as the element of a list
            entry(JavaTypes.OPTIONAL_INT, "Int"),
            entry(JavaTypes.OPTIONAL_LONG, "Long"),
            entry(JavaTypes.OPTIONAL_DOUBLE, "Float"));

    private static final Set<String> BUILT_IN_SCALARS = Set.of("String", "Int", "Float", "Boolean", "ID");

    private static final String HEADER = "# Generated by Micronaut GraphQL from the @GraphQLApi beans of this module.\n\n";

    /**
     * The names of the fields of the {@code PageInfo} type.
     */
    private static final Set<String> PAGE_INFO_FIELDS = Set.of("hasNextPage", "hasPreviousPage", "startCursor", "endCursor");

    private final VisitorContext context;
    private final List<ResolverBinding> bindings;
    private final Map<String, String> configuredScalars;
    private final List<ClassElement> apis;
    private final Set<String> externalDirectives = new HashSet<>();
    private final Element fallback;
    private final Descriptions descriptions;
    private final Set<String> externalTypes = new HashSet<>();
    /**
     * The fields the SDL of the classpath declares, by type, which a local resolver binds to
     * rather than declares again.
     */
    private final Map<String, Set<String>> externalFields = new HashMap<>();
    private final Map<String, String> rootTypes = new LinkedHashMap<>(Map.of(
            "query", "Query", "mutation", "Mutation", "subscription", "Subscription"));
    /**
     * The operations whose root type this module adds to a dependency's explicit schema
     * definition, which an {@code extend schema} definition then names.
     */
    private final Set<String> addedOperations = new HashSet<>();
    private final Map<String, String> owners = new HashMap<>();
    private final Map<String, Map<String, ResolverBinding>> fieldBindings = new TreeMap<>();
    private final Map<String, SDLDefinition<?>> definitions = new TreeMap<>();
    private final Map<String, ObjectType> objects = new TreeMap<>();
    private final Map<String, List<Directive>> customScalars = new TreeMap<>();
    private final Map<String, Set<String>> externalInterfaces = new TreeMap<>();
    /**
     * The object type of each class that the schema has an object type of, by binary class name.
     */
    private final Map<String, String> typeNames = new TreeMap<>();
    private boolean failed;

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
     * @return the object type of each class that {@link #generate()} mapped to one, including the
     * permitted subtypes of the sealed types it mapped to an interface or union, by binary class name
     */
    Map<String, String> typeNames() {
        return typeNames;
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
        List<SDLDefinition<?>> document = new ArrayList<>(directiveDefinitions().values());
        for (ResolverBinding.Kind kind : List.of(ResolverBinding.Kind.QUERY, ResolverBinding.Kind.MUTATION, ResolverBinding.Kind.SUBSCRIPTION)) {
            Map<String, ResolverBinding> fields = roots.get(kind);
            if (fields == null) {
                continue;
            }
            String typeName = rootTypes.get(kind.operation());
            List<FieldDefinition> rootFields = new ArrayList<>();
            for (ResolverBinding binding : fields.values()) {
                if (isExternalField(typeName, binding)) {
                    continue;
                }
                FieldDefinition field = bindingField(typeName, binding);
                if (field != null) {
                    rootFields.add(field);
                }
            }
            if (!externalTypes.contains(typeName)) {
                document.add(ObjectTypeDefinition.newObjectTypeDefinition().name(typeName).fieldDefinitions(rootFields).build());
            } else if (!rootFields.isEmpty()) {
                document.add(ObjectTypeExtensionDefinition.newObjectTypeExtensionDefinition().name(typeName).fieldDefinitions(rootFields).build());
            }
            // the type may be new, or an ordinary object of a dependency that becomes a root
            if (addedOperations.contains(kind.operation())) {
                document.add(SchemaExtensionDefinition.newSchemaExtensionDefinition()
                        .operationTypeDefinition(new OperationTypeDefinition(kind.operation(), new TypeName(typeName)))
                        .build());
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
        for (Map.Entry<String, List<Directive>> scalar : customScalars.entrySet()) {
            if (!externalTypes.contains(scalar.getKey())) {
                definitions.put(scalar.getKey(), ScalarTypeDefinition.newScalarTypeDefinition()
                        .name(scalar.getKey())
                        .directives(scalar.getValue())
                        .build());
            }
        }
        for (Map.Entry<String, Set<String>> ext : externalInterfaces.entrySet()) {
            String typeName = ext.getKey();
            SDLDefinition<?> existing = definitions.get(typeName);
            if (existing instanceof ObjectTypeExtensionDefinition objectExt) {
                // an extension stays one: transform would make it a definition of the dependency's type
                definitions.put(typeName, objectExt.transformExtension(b -> ext.getValue().forEach(i -> b.implementz(new TypeName(i)))));
            } else {
                ObjectTypeExtensionDefinition.Builder builder = ObjectTypeExtensionDefinition.newObjectTypeExtensionDefinition().name(typeName);
                ext.getValue().forEach(i -> builder.implementz(new TypeName(i)));
                definitions.put(typeName, builder.build());
            }
        }
        for (ObjectType object : objects.values()) {
            definitions.put(object.name, object.definition());
        }
        document.addAll(definitions.values());
        if (failed) {
            return null;
        }
        if (document.isEmpty()) {
            // every method resolves a field that a dependency declares
            return "";
        }
        Document.Builder printed = Document.newDocument();
        document.forEach(printed::definition);
        return HEADER + SchemaPrinter.print(printed.build()).stripTrailing() + "\n";
    }

    /**
     * @return the directives that the {@link GraphQLDirectiveDefinition} annotations of the
     * module's classes define, by name
     */
    private Map<String, DirectiveDefinition> directiveDefinitions() {
        Map<String, DirectiveDefinition> definitions = new TreeMap<>();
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
                    definitions.put(name, directive);
                }
            }
        }
        return definitions;
    }

    private void extendExternal(String typeName, Iterable<ResolverBinding> fields) {
        List<FieldDefinition> extension = new ArrayList<>();
        for (ResolverBinding binding : fields) {
            if (isExternalField(typeName, binding)) {
                continue;
            }
            FieldDefinition field = bindingField(typeName, binding);
            if (field != null) {
                extension.add(field);
            }
        }
        if (!extension.isEmpty()) {
            definitions.put(typeName, ObjectTypeExtensionDefinition.newObjectTypeExtensionDefinition()
                    .name(typeName)
                    .fieldDefinitions(extension)
                    .build());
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
     * it, so that nothing but the value reaches the schema.
     *
     * @return the value, or {@code null} if it is not one constant GraphQL value, which has then
     * been reported
     */
    private @Nullable Value<?> parseDefaultValue(String value, Element element, String what) {
        try {
            return new Parser().parseValue(value);
        } catch (RuntimeException e) {
            fail("The default value of " + what + " is not a GraphQL value: " + value, element);
            return null;
        }
    }

    private @Nullable FieldDefinition bindingField(String typeName, ResolverBinding binding) {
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
        if (type.getName().equals(JavaTypes.DATA_FETCHER_RESULT)) {
            type = JavaTypes.elementType(type);
            nonNull = !JavaTypes.isNullableType(type) && (JavaTypes.isNonNullType(type) || nullMarked);
        }
        if (type.getName().equals("void") || type.getName().equals("java.lang.Void") || type.getName().equals("kotlin.Unit")) {
            fail(what + " has no value: its resolver returns " + type.getName(), method);
            return null;
        }
        boolean id = isId(method, type);
        Type<?> ref = outputRef(type, nonNull, id, customScalarName(method, type, id), method, what);
        if (ref == null) {
            return null;
        }
        return field(binding.fieldName(), ref, descriptions.of(method), method, context)
                .inputValueDefinitions(arguments(typeName, binding)).build();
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

    private List<InputValueDefinition> arguments(String typeName, ResolverBinding binding) {
        List<InputValueDefinition> arguments = new ArrayList<>();
        for (ResolverBinding.ArgumentBinding argument : binding.arguments()) {
            ParameterElement parameter = argument.parameter();
            Type<?> ref = inputRef(parameter.getGenericType(), parameter,
                    "The argument " + argument.name() + " of " + typeName + "." + binding.fieldName());
            if (ref != null) {
                InputValueDefinition.Builder input = InputValueDefinition.newInputValueDefinition()
                        .name(argument.name())
                        .type(ref)
                        .description(SchemaFormatting.description(descriptions.ofArgument(parameter, binding.method())))
                        .directives(directives(parameter));
                // a constant GraphQL value, whose type the schema validator checks with the rest of the schema
                String defaultValue = defaultValue(parameter);
                if (defaultValue != null) {
                    Value<?> parsed = parseDefaultValue(defaultValue, parameter, "the argument " + argument.name() + " of "
                            + typeName + "." + binding.fieldName());
                    if (parsed == null) {
                        continue;
                    }
                    input.defaultValue(parsed);
                }
                arguments.add(input.build());
            }
        }
        return arguments;
    }

    private @Nullable Type<?> outputRef(ClassElement declared, boolean nonNull, boolean id,
                                        @Nullable String scalarOverride, Element at, String what) {
        ClassElement type = declared;
        boolean required = nonNull;
        if (type.getName().equals(JavaTypes.OPTIONAL)) {
            type = JavaTypes.elementType(type);
            required = false;
            id = id || JavaTypes.typeAnnotationMetadata(type).hasAnnotation(GraphQLId.class);
            if (scalarOverride == null) {
                scalarOverride = customScalarName(null, type, id);
            }
        }
        // also inside an Optional or an InputValue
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
        Type<?> named = outputType(type, id, scalarOverride, at, what);
        return named == null ? null : required ? new NonNullType(named) : named;
    }

    private @Nullable Type<?> outputType(ClassElement type, boolean id, @Nullable String scalarOverride, Element at, String what) {
        String wholeScalar = collectionScalarName(type);
        if (wholeScalar != null) {
            return named(customScalar(wholeScalar, type, at, what));
        }
        if (JavaTypes.isCollection(type) || JavaTypes.isMulti(type)) {
            ClassElement element = JavaTypes.elementType(type);
            if (element.getName().equals(JavaTypes.DATA_FETCHER_RESULT)) {
                element = JavaTypes.elementType(element);
            }
            boolean elementId = id || JavaTypes.typeAnnotationMetadata(element).hasAnnotation(GraphQLId.class);
            String elementScalar = customScalarName(null, element, elementId);
            if (elementScalar == null) {
                elementScalar = scalarOverride;
            }
            Type<?> inner = outputType(element, elementId, elementScalar, at, what + " element");
            return inner == null ? null : new ListType(isRequired(element, at) ? new NonNullType(inner) : inner);
        }
        if (scalarOverride != null) {
            return named(customScalar(scalarOverride, type, at, what));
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
            return new TypeName("ID");
        }
        if (SCALARS.containsKey(type.getName())) {
            return named(scalar(type, at, what));
        }
        if (type.isEnum()) {
            return named(enumType(type, at, what));
        }
        if (type.getName().equals(CONNECTION)) {
            return named(connection(type, at, what));
        }
        if (type.getName().equals(PAGE_INFO)) {
            // the page information of the connections, which a resolver may also return itself
            return named(pageInfo(at, what));
        }
        if (type.isInterface() || type.isAbstract()) {
            return named(abstractType(type, at, what));
        }
        return named(objectType(type, at, what));
    }

    private static @Nullable Type<?> named(@Nullable String name) {
        return name == null ? null : new TypeName(name);
    }

    private @Nullable String customScalar(String scalar, ClassElement type, Element at, String what) {
        if (!BUILT_IN_SCALARS.contains(scalar)) {
            if (claim(scalar, "the scalar " + scalar, at, what) == Claim.CONFLICT) {
                return null;
            }
            customScalars.putIfAbsent(scalar, SchemaFormatting.typeDirectives(type, context));
        }
        return scalar;
    }

    private @Nullable String scalar(ClassElement type, Element at, String what) {
        String scalar = SCALARS.get(type.getName());
        if (!BUILT_IN_SCALARS.contains(scalar)) {
            if (claim(scalar, "the scalar " + scalar, at, what) == Claim.CONFLICT) {
                return null;
            }
            customScalars.putIfAbsent(scalar, List.of());
        }
        return scalar;
    }

    private @Nullable String objectType(ClassElement type, Element at, String what) {
        String name = JavaTypes.graphQLName(type);
        Claim claim = claim(name, "the class " + JavaTypes.describe(type), at, what);
        if (claim != Claim.NEW) {
            if (claim == Claim.EXISTING) {
                typeNames.put(type.getName(), name);
                return name;
            }
            return null;
        }
        if (!type.hasStereotype(JavaTypes.INTROSPECTED)) {
            fail(what + " has the type " + type.getName() + ", whose properties are read through bean introspection,"
                    + " but it is not annotated with @Introspected or @Serdeable", at);
            return null;
        }
        ObjectType object = new ObjectType(name, SchemaFormatting.description(descriptions.of(type)), SchemaFormatting.typeDirectives(type, context));
        objects.put(name, object);
        object.fields.addAll(outputFields(name, type, true));
        if (object.fields.isEmpty()) {
            fail(type.getName() + " has no readable properties and no @Field methods, so the GraphQL type " + name
                    + " would have no fields", at);
            return null;
        }
        typeNames.put(type.getName(), name);
        return name;
    }

    private List<FieldDefinition> outputFields(String typeName, ClassElement type, boolean withResolvers) {
        Map<String, ResolverBinding> resolved = withResolvers ? fieldBindings.getOrDefault(typeName, Map.of()) : Map.of();
        List<FieldDefinition> fields = new ArrayList<>();
        for (PropertyElement property : JavaTypes.beanProperties(type)) {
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
            boolean id = isId(property, propertyType);
            Type<?> ref = outputRef(propertyType, nonNull, id, customScalarName(property, propertyType, id),
                    property, "The field " + typeName + "." + name);
            if (ref != null) {
                fields.add(field(name, ref, descriptions.ofProperty(property, type), property, context).build());
            }
        }
        for (ResolverBinding binding : resolved.values()) {
            FieldDefinition field = bindingField(typeName, binding);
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
        List<FieldDefinition> fields = outputFields(name, type, false);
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
                typeNames.put(member.getName(), memberGraphQLName);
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
            UnionTypeDefinition.Builder union = UnionTypeDefinition.newUnionTypeDefinition()
                    .name(name)
                    .description(SchemaFormatting.description(descriptions.of(type)))
                    .directives(SchemaFormatting.typeDirectives(type, context));
            memberNames.forEach(member -> union.memberType(new TypeName(member)));
            definitions.put(name, union.build());
        } else {
            definitions.put(name, InterfaceTypeDefinition.newInterfaceTypeDefinition()
                    .name(name)
                    .description(SchemaFormatting.description(descriptions.of(type)))
                    .directives(SchemaFormatting.typeDirectives(type, context))
                    .definitions(fields)
                    .build());
        }
        return name;
    }

    /**
     * The fields of the accessors that a sealed interface declares in the style of a record, as
     * {@code String title()}, which are no bean properties, when every class that implements it is
     * a record whose component implements the accessor.
     */
    private List<FieldDefinition> recordAccessorFields(String typeName, ClassElement type, List<ClassElement> members) {
        if (!type.isInterface() || members.stream().anyMatch(member -> !member.isRecord())) {
            return List.of();
        }
        Set<String> properties = new HashSet<>();
        type.getBeanProperties().forEach(property -> properties.add(property.getName()));
        List<FieldDefinition> fields = new ArrayList<>();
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
            boolean id = isId(method, returnType);
            Type<?> ref = outputRef(returnType, nonNull, id, customScalarName(method, returnType, id),
                    method, "The field " + typeName + "." + name);
            if (ref != null) {
                fields.add(field(name, ref, descriptions.of(method), method, context).build());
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
        EnumTypeDefinition.Builder enumType = EnumTypeDefinition.newEnumTypeDefinition()
                .name(name)
                .description(SchemaFormatting.description(descriptions.of(type)))
                .directives(SchemaFormatting.typeDirectives(type, context));
        if (type instanceof EnumElement enumElement) {
            for (EnumConstantElement constant : enumElement.elements()) {
                EnumValueDefinition.Builder value = EnumValueDefinition.newEnumValueDefinition()
                        .name(JavaTypes.graphQLName(constant, constant.getName()))
                        .description(SchemaFormatting.description(descriptions.of(constant)))
                        .directives(directives(constant));
                enumType.enumValueDefinition(value.build());
            }
        }
        definitions.put(name, enumType.build());
        return name;
    }

    private @Nullable String connection(ClassElement type, Element at, String what) {
        ClassElement node = type.getFirstTypeArgument().orElse(null);
        if (node == null || JavaTypes.isUntyped(node)) {
            fail(what + " is a Connection without a node type. Declare it as Connection<T> of a concrete type", at);
            return null;
        }
        Type<?> nodeType = outputType(node, false, customScalarName(null, node, false), at, what + " node");
        if (nodeType == null) {
            return null;
        }
        if (!(nodeType instanceof TypeName named)) {
            fail(what + " is a Connection of lists, which the connection types cannot express", at);
            return null;
        }
        String nodeName = named.getName();
        String connection = nodeName + "Connection";
        String edge = nodeName + "Edge";
        if (claim(connection, "the Connection of " + nodeName, at, what) == Claim.NEW) {
            ObjectType connectionType = new ObjectType(connection, null, List.of());
            Map<String, ResolverBinding> connectionBindings = fieldBindings.getOrDefault(connection, Map.of());
            connectionType.fields.add(generatedField(connection, "edges",
                    new NonNullType(new ListType(new NonNullType(new TypeName(edge)))), connectionBindings));
            connectionType.fields.add(generatedField(connection, "pageInfo", new NonNullType(new TypeName("PageInfo")), connectionBindings));
            for (ResolverBinding binding : connectionBindings.values()) {
                if (binding.fieldName().equals("edges") || binding.fieldName().equals("pageInfo")) {
                    // the resolver replaces the generated field, which stays declared once
                    continue;
                }
                FieldDefinition field = bindingField(connection, binding);
                if (field != null) {
                    connectionType.fields.add(field);
                }
            }
            objects.put(connection, connectionType);
        }
        if (claim(edge, "the Connection of " + nodeName, at, what) == Claim.NEW) {
            ObjectType edgeType = new ObjectType(edge, null, List.of());
            Map<String, ResolverBinding> edgeBindings = fieldBindings.getOrDefault(edge, Map.of());
            edgeType.fields.add(generatedField(edge, "node", new NonNullType(new TypeName(nodeName)), edgeBindings));
            edgeType.fields.add(generatedField(edge, "cursor", new NonNullType(new TypeName("String")), edgeBindings));
            for (ResolverBinding binding : edgeBindings.values()) {
                if (binding.fieldName().equals("node") || binding.fieldName().equals("cursor")) {
                    // the resolver replaces the generated field, which stays declared once
                    continue;
                }
                FieldDefinition field = bindingField(edge, binding);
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
            ObjectType pageInfo = new ObjectType("PageInfo", null, List.of());
            Map<String, ResolverBinding> pageInfoBindings = fieldBindings.getOrDefault("PageInfo", Map.of());
            pageInfo.fields.add(generatedField("PageInfo", "hasNextPage", new NonNullType(new TypeName("Boolean")), pageInfoBindings));
            pageInfo.fields.add(generatedField("PageInfo", "hasPreviousPage", new NonNullType(new TypeName("Boolean")), pageInfoBindings));
            pageInfo.fields.add(generatedField("PageInfo", "startCursor", new TypeName("String"), pageInfoBindings));
            pageInfo.fields.add(generatedField("PageInfo", "endCursor", new TypeName("String"), pageInfoBindings));
            for (ResolverBinding binding : pageInfoBindings.values()) {
                if (PAGE_INFO_FIELDS.contains(binding.fieldName())) {
                    // the resolver replaces the generated field, which stays declared once
                    continue;
                }
                FieldDefinition field = bindingField("PageInfo", binding);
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
    private FieldDefinition generatedField(String typeName, String name, Type<?> type, Map<String, ResolverBinding> bindings) {
        ResolverBinding binding = bindings.get(name);
        if (binding == null) {
            return field(name, type);
        }
        MethodElement method = binding.method();
        return field(name, type, descriptions.of(method), method, context)
                .inputValueDefinitions(arguments(typeName, binding)).build();
    }

    private @Nullable Type<?> inputRef(ClassElement declared, Element element, String what) {
        ClassElement type = declared;
        boolean id = isId(element, type);
        String scalarOverride = customScalarName(element, type, id);
        boolean required = !JavaTypes.isNullable(element, type) && (type.isPrimitive() && !type.isArray() || JavaTypes.isNonNull(element, type));
        ClassElement unwrapped = unwrapInput(type);
        if (unwrapped != type) {
            type = unwrapped;
            required = false;
            id = id || JavaTypes.typeAnnotationMetadata(type).hasAnnotation(GraphQLId.class);
            if (scalarOverride == null) {
                scalarOverride = customScalarName(null, type, id);
            }
        }
        Type<?> named = inputType(type, id, scalarOverride, element, what);
        return named == null ? null : required ? new NonNullType(named) : named;
    }

    /**
     * @param type the type of an argument, an input field, or an element of a list of either
     * @return the type that an {@code Optional}, an {@code InputValue} or an {@code OptionalInt},
     * {@code OptionalLong} or {@code OptionalDouble} wraps, whose value is nullable, or the type
     * itself if it is none of them
     */
    private static ClassElement unwrapInput(ClassElement type) {
        ClassElement unwrapped = type;
        if (type.getName().equals(JavaTypes.OPTIONAL) || type.getName().equals(JavaTypes.INPUT_VALUE)) {
            unwrapped = JavaTypes.elementType(type);
        }
        return switch (unwrapped.getName()) {
            case JavaTypes.OPTIONAL_INT -> PrimitiveElement.INT;
            case JavaTypes.OPTIONAL_LONG -> PrimitiveElement.LONG;
            case JavaTypes.OPTIONAL_DOUBLE -> PrimitiveElement.DOUBLE;
            default -> unwrapped;
        };
    }

    private @Nullable Type<?> inputType(ClassElement type, boolean id, @Nullable String scalarOverride, Element at, String what) {
        String wholeScalar = collectionScalarName(type);
        if (wholeScalar != null) {
            return named(customScalar(wholeScalar, type, at, what));
        }
        if (JavaTypes.isCollection(type)) {
            ClassElement declaredElement = JavaTypes.elementType(type);
            boolean elementId = id || JavaTypes.typeAnnotationMetadata(declaredElement).hasAnnotation(GraphQLId.class);
            String elementScalar = customScalarName(null, declaredElement, elementId);
            // an element can be wrapped as an argument can, such as in a List<InputValue<Integer>>:
            // it is then nullable, and its type is the wrapped one
            ClassElement element = unwrapInput(declaredElement);
            if (element != declaredElement) {
                elementId = elementId || JavaTypes.typeAnnotationMetadata(element).hasAnnotation(GraphQLId.class);
                if (elementScalar == null) {
                    elementScalar = customScalarName(null, element, elementId);
                }
            }
            if (elementScalar == null) {
                elementScalar = scalarOverride;
            }
            boolean requiredElement = element == declaredElement && isRequired(element, at);
            Type<?> inner = inputType(element, elementId, elementScalar, at, what + " element");
            return inner == null ? null : new ListType(requiredElement ? new NonNullType(inner) : inner);
        }
        if (scalarOverride != null) {
            return named(customScalar(scalarOverride, type, at, what));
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
            return new TypeName("ID");
        }
        if (scalarType) {
            return named(scalar(type, at, what));
        }
        if (type.isEnum()) {
            return named(enumType(type, at, what));
        }
        return named(inputObject(type, at, what));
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
        Map<String, InputValueDefinition> fields = new LinkedHashMap<>();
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
                Type<?> ref = inputRef(parameter.getGenericType(), parameter, "The input field " + name + "." + fieldName);
                if (ref != null) {
                    InputValueDefinition field = inputField(fieldName, ref,
                            SchemaFormatting.description(descriptions.ofConstructorParameter(parameter, constructor, type)),
                            directives(parameter), parameter, parameter.getGenericType(), name);
                    if (field != null) {
                        fields.put(fieldName, field);
                    }
                }
            }
        }
        Map<String, String> propertiesByField = new HashMap<>();
        for (PropertyElement property : JavaTypes.beanProperties(type)) {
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
            Type<?> ref = inputRef(property.getGenericType(), property, "The input field " + name + "." + fieldName);
            if (ref != null) {
                InputValueDefinition field = inputField(fieldName, ref,
                        SchemaFormatting.description(descriptions.ofProperty(property, type)),
                        directives(property), property, property.getGenericType(), name);
                if (field != null) {
                    fields.put(fieldName, field);
                }
            }
        }
        if (fields.isEmpty()) {
            fail(type.getName() + " has no constructor parameters or writable properties, so the input type " + name
                    + " would have no fields", at);
            return null;
        }
        definitions.put(name, InputObjectTypeDefinition.newInputObjectDefinition()
                .name(name)
                .description(SchemaFormatting.description(descriptions.of(type)))
                .directives(SchemaFormatting.typeDirectives(type, context))
                .inputValueDefinitions(new ArrayList<>(fields.values()))
                .build());
        return name;
    }

    /**
     * @param id whether the value is an {@code ID}, which a scalar that the build options map its
     *           type to does not replace: a {@code long} with {@code @GraphQLId} is an {@code ID}
     *           whatever scalar {@code long} is mapped to
     * @return the scalar that an annotation, or else the build options, map the type to, or
     * {@code null} for none
     */
    private @Nullable String customScalarName(@Nullable Element at, ClassElement type, boolean id) {
        if (at != null && at.hasAnnotation(GraphQLScalar.class)) {
            return at.stringValue(GraphQLScalar.class).filter(s -> !s.isBlank()).orElse(type.getSimpleName());
        }
        if (JavaTypes.typeAnnotationMetadata(type).hasAnnotation(GraphQLScalar.class)) {
            return JavaTypes.typeAnnotationMetadata(type).stringValue(GraphQLScalar.class)
                    .filter(s -> !s.isBlank()).orElse(type.getSimpleName());
        }
        if (type.hasAnnotation(GraphQLScalar.class)) {
            return type.stringValue(GraphQLScalar.class).filter(s -> !s.isBlank()).orElse(type.getSimpleName());
        }
        return id ? null : configuredScalars.get(type.getName());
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
        return at.hasAnnotation(GraphQLId.class) || JavaTypes.typeAnnotationMetadata(type).hasAnnotation(GraphQLId.class);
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
     * @return the directives of an element, with the reason of a {@link Deprecated} that its
     * documentation comment gives
     */
    private List<Directive> directives(Element element) {
        return SchemaFormatting.directives(element, context,
                element.hasAnnotation(Deprecated.class) ? descriptions.deprecation(element) : null);
    }

    private void fail(String message, Element at) {
        failed = true;
        context.fail(message, at);
    }

    /**
     * A field of a Java element: with its description and directives.
     */
    private FieldDefinition.Builder field(String name, Type<?> type, @Nullable String description, Element element,
                                          VisitorContext context) {
        return FieldDefinition.newFieldDefinition()
                .name(name)
                .type(type)
                .description(SchemaFormatting.description(description))
                .directives(directives(element));
    }

    private static FieldDefinition field(String name, Type<?> type) {
        return FieldDefinition.newFieldDefinition().name(name).type(type).build();
    }

    /**
     * An input field, with its default value: that of {@code @Bindable(defaultValue = ...)} on the
     * element, converted to a GraphQL value of the type of the field, or the constant GraphQL value
     * that Micronaut GraphQL for MicroProfile gives an element with a JSON object or list as the
     * {@code @DefaultValue} of MicroProfile GraphQL. The field is then nullable, as MicroProfile
     * GraphQL makes it, so that a client may leave it out for the default.
     *
     * @param javaType the Java type of the element
     * @return the field, or {@code null} if its default value is not a value of its type, which has
     * been reported
     */
    private @Nullable InputValueDefinition inputField(String name, Type<?> type, @Nullable Description description,
                                                      List<Directive> directives, Element element, ClassElement javaType,
                                                      String typeName) {
        InputValueDefinition.Builder field = InputValueDefinition.newInputValueDefinition()
                .name(name)
                .type(type)
                .description(description)
                .directives(directives);
        String what = "the input field " + typeName + "." + name;
        String defaultValue = JavaTypes.inputDefaultValue(element);
        Value<?> parsed = null;
        if (defaultValue != null) {
            parsed = parseDefaultValue(defaultValue, element, what);
            if (parsed == null) {
                return null;
            }
        } else {
            String bindable = BindableDefaults.of(element);
            if (bindable != null) {
                try {
                    parsed = BindableDefaults.toGraphQLValue(bindable, javaType, type);
                } catch (IllegalArgumentException e) {
                    fail(BindableDefaults.invalid(bindable, element, typeName + "." + name, type, e), element);
                    return null;
                }
            }
        }
        if (parsed != null) {
            field.type(type instanceof NonNullType nonNull ? nonNull.getType() : type).defaultValue(parsed);
        }
        return field.build();
    }

    private static ObjectTypeDefinition objectDefinition(String name, FieldDefinition... fields) {
        return ObjectTypeDefinition.newObjectTypeDefinition().name(name).fieldDefinitions(List.of(fields)).build();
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
        private final @Nullable Description description;
        private final List<Directive> directives;
        private final List<FieldDefinition> fields = new ArrayList<>();
        private final Set<String> interfaces = new TreeSet<>();

        private ObjectType(String name, @Nullable Description description, List<Directive> directives) {
            this.name = name;
            this.description = description;
            this.directives = directives;
        }

        private ObjectTypeDefinition definition() {
            ObjectTypeDefinition.Builder definition = ObjectTypeDefinition.newObjectTypeDefinition()
                    .name(name)
                    .description(description)
                    .directives(directives)
                    .fieldDefinitions(fields);
            interfaces.forEach(implemented -> definition.implementz(new TypeName(implemented)));
            return definition.build();
        }
    }
}
