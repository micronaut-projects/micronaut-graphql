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

import graphql.language.AstPrinter;
import graphql.language.Description;
import graphql.language.Directive;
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
import graphql.parser.Parser;
import graphql.schema.idl.SchemaParser;
import graphql.schema.idl.TypeDefinitionRegistry;
import graphql.schema.idl.errors.SchemaProblem;
import io.micronaut.graphql.annotation.Argument;
import io.micronaut.graphql.annotation.GraphQLDescription;
import io.micronaut.graphql.annotation.GraphQLId;
import io.micronaut.graphql.annotation.GraphQLName;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.Element;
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
import java.util.LinkedHashSet;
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
 * and printed by it, so that names, descriptions and values are always written as valid SDL.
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

    private static final String CONTINUATION = "kotlin.coroutines.Continuation";

    private static final String DEPRECATED = "deprecated";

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
            entry("java.time.Instant", "DateTime"));

    private static final Set<String> BUILT_IN_SCALARS = Set.of("String", "Int", "Float", "Boolean", "ID");

    private static final String HEADER = "# Generated by Micronaut GraphQL from the @GraphQLApi beans of this module.\n\n";

    private final VisitorContext context;
    private final List<ResolverBinding> bindings;
    private final Element fallback;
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
    private final Map<String, Map<String, ResolverBinding>> fieldBindings = new LinkedHashMap<>();
    private final Map<String, SDLDefinition<?>> definitions = new TreeMap<>();
    private final Map<String, ObjectType> objects = new TreeMap<>();
    private final Set<String> scalars = new TreeSet<>();
    private boolean failed;

    /**
     * @param context  the visitor context
     * @param bindings the resolver methods of the module
     * @param files    the SDL files of the classpath, which the generated schema extends
     * @param fallback the element to report errors on that no Java element causes
     */
    SchemaGenerator(VisitorContext context, List<ResolverBinding> bindings, SchemaFiles files, Element fallback) {
        this.context = context;
        this.bindings = bindings;
        this.fallback = fallback;
        TypeDefinitionRegistry external = new TypeDefinitionRegistry();
        SchemaParser parser = new SchemaParser();
        for (String sdl : files.externalFiles().values()) {
            try {
                external.merge(parser.parse(sdl));
            } catch (SchemaProblem e) {
                // reported by the schema validator
            }
        }
        externalTypes.addAll(external.types().keySet());
        externalTypes.addAll(external.scalars().keySet());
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
            Map<String, ResolverBinding> fields = binding.kind() == ResolverBinding.Kind.FIELD
                    ? fieldBindings.computeIfAbsent(binding.typeName(), name -> new LinkedHashMap<>())
                    : roots.computeIfAbsent(binding.kind(), kind -> new LinkedHashMap<>());
            // a field resolved twice is reported by the schema validator
            fields.putIfAbsent(binding.fieldName(), binding);
        }
        if (!roots.containsKey(ResolverBinding.Kind.QUERY) && !externalTypes.contains(rootTypes.get("query"))) {
            fail("A schema needs a query type, but no @Query method was found. Add a @Query method to a @GraphQLApi bean,"
                    + " or add SDL files under src/main/resources/graphql", fallback);
            return null;
        }
        List<SDLDefinition<?>> document = new ArrayList<>();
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
        for (String scalar : scalars) {
            if (!externalTypes.contains(scalar)) {
                definitions.put(scalar, ScalarTypeDefinition.newScalarTypeDefinition().name(scalar).build());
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
        return HEADER + print(printed.build()).stripTrailing() + "\n";
    }

    /**
     * Prints the document. The printer of GraphQL Java writes the arguments of a field with a description
     * one to a line without indenting them, closing the list on the last one's line, and a described argument
     * of a field without one inside the field's line, so a field with a description or a described argument
     * is printed again here: its arguments stay on its line, or, when one has a description of its own, are
     * indented on lines of their own with the list closed on a line after them.
     */
    private static String print(Document document) {
        String sdl = AstPrinter.printAst(document);
        Set<FieldDefinition> seen = new HashSet<>();
        for (var definition : document.getDefinitions()) {
            List<FieldDefinition> fields;
            if (definition instanceof ObjectTypeDefinition object) {
                fields = object.getFieldDefinitions();
            } else if (definition instanceof InterfaceTypeDefinition anInterface) {
                fields = anInterface.getFieldDefinitions();
            } else {
                continue;
            }
            for (FieldDefinition field : fields) {
                if (!field.getInputValueDefinitions().isEmpty()
                        && (field.getDescription() != null || hasDescribedArgument(field)) && seen.add(field)) {
                    sdl = sdl.replace(indent(AstPrinter.printAst(field), "  "), printField(field));
                }
            }
        }
        return sdl;
    }

    private static String printField(FieldDefinition field) {
        FieldDefinition undescribed = field.transform(builder -> builder.description(null));
        String description = AstPrinter.printAst(field.transform(builder -> builder.inputValueDefinitions(List.of())));
        // the description's line, without the field that follows it
        description = description.substring(0, description.lastIndexOf('\n') + 1);
        if (!hasDescribedArgument(field)) {
            return indent(description + AstPrinter.printAst(undescribed), "  ");
        }
        StringBuilder printed = new StringBuilder(description).append(field.getName()).append("(\n");
        for (InputValueDefinition argument : field.getInputValueDefinitions()) {
            printed.append(indent(AstPrinter.printAst(argument), "  ")).append('\n');
        }
        String rest = AstPrinter.printAst(undescribed.transform(builder -> builder.inputValueDefinitions(List.of())));
        printed.append(')').append(rest.substring(field.getName().length()));
        return indent(printed.toString(), "  ");
    }

    private static boolean hasDescribedArgument(FieldDefinition field) {
        return field.getInputValueDefinitions().stream().anyMatch(argument -> argument.getDescription() != null);
    }

    private static String indent(String text, String indent) {
        return indent + text.replace("\n", "\n" + indent);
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
    private @Nullable Value<?> parseDefaultValue(String value, ParameterElement parameter, String what) {
        try {
            return new Parser().parseValue(value);
        } catch (RuntimeException e) {
            fail("The default value of " + what + " is not a GraphQL value: " + value, parameter);
            return null;
        }
    }

    private @Nullable FieldDefinition bindingField(String typeName, ResolverBinding binding) {
        MethodElement method = binding.method();
        String what = "The field " + typeName + "." + binding.fieldName();
        ClassElement type = method.getGenericReturnType();
        boolean nonNull;
        if (method.isSuspend()) {
            type = suspendResult(method);
            nonNull = JavaTypes.isNonNullType(type);
        } else {
            nonNull = !JavaTypes.isNullable(method, type) && (type.isPrimitive() && !type.isArray() || JavaTypes.isNonNull(method, type));
        }
        if (binding.kind() == ResolverBinding.Kind.SUBSCRIPTION) {
            type = JavaTypes.elementType(type);
            nonNull = JavaTypes.isNonNullType(type);
        }
        if (JavaTypes.isSingle(type)) {
            type = GraphQLApiVisitor.unwrapSingle(type);
            // a stage declared non-null can still complete with null
            nonNull = !JavaTypes.isNullableType(type) && (nonNull || JavaTypes.isNonNullType(type));
        }
        if (binding.batched()) {
            List<ClassElement> arguments = JavaTypes.typeArguments(type);
            type = JavaTypes.isMap(type) ? arguments.size() > 1 ? arguments.get(1) : ClassElement.of(Object.class) : JavaTypes.elementType(type);
            nonNull = JavaTypes.isNonNullType(type);
        }
        if (type.getName().equals("void") || type.getName().equals("java.lang.Void") || type.getName().equals("kotlin.Unit")) {
            fail(what + " has no value: its resolver returns " + type.getName(), method);
            return null;
        }
        Type<?> ref = outputRef(type, nonNull, method.hasAnnotation(GraphQLId.class), method, what);
        if (ref == null) {
            return null;
        }
        return field(binding.fieldName(), ref, method).inputValueDefinitions(arguments(typeName, binding)).build();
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
                        .description(description(parameter));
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

    private @Nullable Type<?> outputRef(ClassElement declared, boolean nonNull, boolean id, Element at, String what) {
        ClassElement type = declared;
        boolean required = nonNull;
        if (type.getName().equals(JavaTypes.OPTIONAL)) {
            type = JavaTypes.elementType(type);
            required = false;
        }
        Type<?> named = outputType(type, id, at, what);
        return named == null ? null : required ? new NonNullType(named) : named;
    }

    private @Nullable Type<?> outputType(ClassElement type, boolean id, Element at, String what) {
        if (JavaTypes.isCollection(type) || JavaTypes.isMulti(type)) {
            ClassElement element = JavaTypes.elementType(type);
            Type<?> inner = outputType(element, id, at, what + " element");
            return inner == null ? null : new ListType(isRequired(element) ? new NonNullType(inner) : inner);
        }
        if (id) {
            return new TypeName("ID");
        }
        if (SCALARS.containsKey(type.getName())) {
            return named(scalar(type, at, what));
        }
        if (JavaTypes.isMap(type)) {
            fail(what + " is a Map, which has no GraphQL type. Use a class or record", at);
            return null;
        }
        if (JavaTypes.isUntyped(type)) {
            fail(what + " has no GraphQL type: " + type.getName() + " stands for any value. Declare a concrete type", at);
            return null;
        }
        if (type.isEnum()) {
            return named(enumType(type, at, what));
        }
        if (type.getName().equals(CONNECTION)) {
            return named(connection(type, at, what));
        }
        if (type.isInterface() || type.isAbstract()) {
            return named(abstractType(type, at, what));
        }
        return named(objectType(type, at, what));
    }

    private static @Nullable Type<?> named(@Nullable String name) {
        return name == null ? null : new TypeName(name);
    }

    private @Nullable String scalar(ClassElement type, Element at, String what) {
        String scalar = SCALARS.get(type.getName());
        if (!BUILT_IN_SCALARS.contains(scalar)) {
            if (claim(scalar, "the scalar " + scalar, at, what) == Claim.CONFLICT) {
                return null;
            }
            scalars.add(scalar);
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
        ObjectType object = new ObjectType(name, description(type));
        objects.put(name, object);
        object.fields.addAll(outputFields(name, type, true));
        if (object.fields.isEmpty()) {
            fail(type.getName() + " has no readable properties and no @Field methods, so the GraphQL type " + name
                    + " would have no fields", at);
            return null;
        }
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
            Type<?> ref = outputRef(propertyType, nonNull, property.hasAnnotation(GraphQLId.class), property,
                    "The field " + typeName + "." + name);
            if (ref != null) {
                fields.add(field(name, ref, property).build());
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
        List<ClassElement> members = JavaTypes.concreteSubtypes(type);
        if (members.isEmpty()) {
            fail(type.getName() + " has no concrete permitted subtypes, so the GraphQL type " + name + " would have no members", at);
            return null;
        }
        List<FieldDefinition> fields = outputFields(name, type, false);
        if (fieldBindings.containsKey(name)) {
            fail("The @Field methods of " + name + " resolve fields of an interface or union. Declare them for each of its"
                    + " object types instead", fieldBindings.get(name).values().iterator().next().method());
        }
        List<String> memberNames = new ArrayList<>();
        for (ClassElement member : members) {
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
            UnionTypeDefinition.Builder union = UnionTypeDefinition.newUnionTypeDefinition().name(name).description(description(type));
            memberNames.forEach(member -> union.memberType(new TypeName(member)));
            definitions.put(name, union.build());
        } else {
            definitions.put(name, InterfaceTypeDefinition.newInterfaceTypeDefinition()
                    .name(name)
                    .description(description(type))
                    .definitions(fields)
                    .build());
        }
        return name;
    }

    private @Nullable String enumType(ClassElement type, Element at, String what) {
        String name = JavaTypes.graphQLName(type);
        Claim claim = claim(name, "the enum " + type.getName(), at, what);
        if (claim != Claim.NEW) {
            return claim == Claim.EXISTING ? name : null;
        }
        EnumTypeDefinition.Builder enumType = EnumTypeDefinition.newEnumTypeDefinition().name(name).description(description(type));
        if (type instanceof EnumElement enumElement) {
            for (EnumConstantElement constant : enumElement.elements()) {
                EnumValueDefinition.Builder value = EnumValueDefinition.newEnumValueDefinition()
                        .name(constant.stringValue(GraphQLName.class).orElse(constant.getName()))
                        .description(description(constant));
                if (isDeprecated(constant)) {
                    value.directive(new Directive(DEPRECATED));
                }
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
        Type<?> nodeType = outputType(node, false, at, what + " node");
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
            definitions.put(connection, objectDefinition(connection,
                    field("edges", new NonNullType(new ListType(new NonNullType(new TypeName(edge))))),
                    field("pageInfo", new NonNullType(new TypeName("PageInfo")))));
        }
        if (claim(edge, "the Connection of " + nodeName, at, what) == Claim.NEW) {
            definitions.put(edge, objectDefinition(edge,
                    field("node", new NonNullType(new TypeName(nodeName))),
                    field("cursor", new NonNullType(new TypeName("String")))));
        }
        if (claim("PageInfo", "the Connection page information", at, what) == Claim.NEW) {
            definitions.put("PageInfo", objectDefinition("PageInfo",
                    field("hasNextPage", new NonNullType(new TypeName("Boolean"))),
                    field("hasPreviousPage", new NonNullType(new TypeName("Boolean"))),
                    field("startCursor", new TypeName("String")),
                    field("endCursor", new TypeName("String"))));
        }
        return connection;
    }

    private @Nullable Type<?> inputRef(ClassElement declared, Element element, String what) {
        ClassElement type = declared;
        boolean required = !JavaTypes.isNullable(element, type) && (type.isPrimitive() && !type.isArray() || JavaTypes.isNonNull(element, type));
        if (type.getName().equals(JavaTypes.OPTIONAL) || type.getName().equals(JavaTypes.INPUT_VALUE)) {
            type = JavaTypes.elementType(type);
            required = false;
        }
        Type<?> named = inputType(type, element.hasAnnotation(GraphQLId.class), element, what);
        return named == null ? null : required ? new NonNullType(named) : named;
    }

    private @Nullable Type<?> inputType(ClassElement type, boolean id, Element at, String what) {
        if (JavaTypes.isCollection(type)) {
            ClassElement element = JavaTypes.elementType(type);
            Type<?> inner = inputType(element, id, at, what + " element");
            return inner == null ? null : new ListType(isRequired(element) ? new NonNullType(inner) : inner);
        }
        if (id) {
            return new TypeName("ID");
        }
        if (SCALARS.containsKey(type.getName())) {
            return named(scalar(type, at, what));
        }
        if (JavaTypes.isMap(type) || JavaTypes.isUntyped(type)) {
            fail(what + " has the type " + type.getName() + ", which has no GraphQL input type. Use a class or record", at);
            return null;
        }
        if (type.isEnum()) {
            return named(enumType(type, at, what));
        }
        if (type.isInterface() || type.isAbstract() || type.getName().equals(CONNECTION) || JavaTypes.isMulti(type)) {
            fail(what + " has the type " + type.getName() + ". An input must be a concrete class or record", at);
            return null;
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
        MethodElement constructor = type.getPrimaryConstructor().orElse(null);
        if (constructor != null) {
            for (ParameterElement parameter : constructor.getParameters()) {
                if (JavaTypes.isIgnored(type, parameter.getName())) {
                    // the schema validator reports one the input cannot be built without
                    continue;
                }
                String fieldName = JavaTypes.graphQLName(parameter, parameter.getName());
                Type<?> ref = inputRef(parameter.getGenericType(), parameter, "The input field " + name + "." + fieldName);
                if (ref != null) {
                    fields.put(fieldName, inputField(fieldName, ref, description(parameter, type, parameter.getName())));
                }
            }
        }
        for (PropertyElement property : JavaTypes.beanProperties(type)) {
            String fieldName = JavaTypes.graphQLName(property, property.getName());
            if (property.isReadOnly() || JavaTypes.isIgnoredInput(property) || fields.containsKey(fieldName)) {
                continue;
            }
            Type<?> ref = inputRef(property.getGenericType(), property, "The input field " + name + "." + fieldName);
            if (ref != null) {
                fields.put(fieldName, inputField(fieldName, ref, description(property)));
            }
        }
        if (fields.isEmpty()) {
            fail(type.getName() + " has no constructor parameters or writable properties, so the input type " + name
                    + " would have no fields", at);
            return null;
        }
        definitions.put(name, InputObjectTypeDefinition.newInputObjectDefinition()
                .name(name)
                .description(description(type))
                .inputValueDefinitions(new ArrayList<>(fields.values()))
                .build());
        return name;
    }

    private static boolean isRequired(ClassElement element) {
        return element.isPrimitive() && !element.isArray() || JavaTypes.isNonNullType(element);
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

    private void fail(String message, Element at) {
        failed = true;
        context.fail(message, at);
    }

    /**
     * The description of an element, printed as an escaped string rather than a block string,
     * which the printer of GraphQL Java writes as it is, so that no text can end it early.
     */
    private static @Nullable Description description(Element element) {
        return element.stringValue(GraphQLDescription.class).map(text -> new Description(text, null, false)).orElse(null);
    }

    /**
     * The description of a constructor parameter, or else of the record component or property
     * of the same name.
     */
    private static @Nullable Description description(ParameterElement parameter, ClassElement type, String name) {
        Description description = description((Element) parameter);
        if (description != null) {
            return description;
        }
        for (PropertyElement property : JavaTypes.beanProperties(type)) {
            if (property.getName().equals(name)) {
                return description(property);
            }
        }
        return null;
    }

    private static boolean isDeprecated(Element element) {
        return element.hasAnnotation(Deprecated.class) || element.hasAnnotation("kotlin.Deprecated");
    }

    /**
     * A field of a Java element: with its description, and deprecated if the element is.
     */
    private static FieldDefinition.Builder field(String name, Type<?> type, Element element) {
        FieldDefinition.Builder field = FieldDefinition.newFieldDefinition().name(name).type(type).description(description(element));
        if (isDeprecated(element)) {
            field.directive(new Directive(DEPRECATED));
        }
        return field;
    }

    private static FieldDefinition field(String name, Type<?> type) {
        return FieldDefinition.newFieldDefinition().name(name).type(type).build();
    }

    private static InputValueDefinition inputField(String name, Type<?> type, @Nullable Description description) {
        return InputValueDefinition.newInputValueDefinition().name(name).type(type).description(description).build();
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
        private final List<FieldDefinition> fields = new ArrayList<>();
        private final Set<String> interfaces = new LinkedHashSet<>();

        private ObjectType(String name, @Nullable Description description) {
            this.name = name;
            this.description = description;
        }

        private ObjectTypeDefinition definition() {
            ObjectTypeDefinition.Builder definition = ObjectTypeDefinition.newObjectTypeDefinition()
                    .name(name)
                    .description(description)
                    .fieldDefinitions(fields);
            interfaces.forEach(implemented -> definition.implementz(new TypeName(implemented)));
            return definition.build();
        }
    }
}
