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

import graphql.GraphQLError;
import graphql.language.ArrayValue;
import graphql.language.AstPrinter;
import graphql.language.EnumTypeDefinition;
import graphql.language.FloatValue;
import graphql.language.EnumValueDefinition;
import graphql.language.FieldDefinition;
import graphql.language.InputObjectTypeDefinition;
import graphql.language.InputValueDefinition;
import graphql.language.IntValue;
import graphql.language.InterfaceTypeDefinition;
import graphql.language.ListType;
import graphql.language.Node;
import graphql.language.NonNullType;
import graphql.language.NullValue;
import graphql.language.ObjectField;
import graphql.language.ObjectValue;
import graphql.language.ObjectTypeDefinition;
import graphql.language.OperationTypeDefinition;
import graphql.language.ScalarTypeDefinition;
import graphql.language.SourceLocation;
import graphql.language.Type;
import graphql.language.TypeDefinition;
import graphql.language.TypeName;
import graphql.language.UnionTypeDefinition;
import graphql.language.Value;
import graphql.parser.MultiSourceReader;
import graphql.parser.Parser;
import graphql.schema.idl.RuntimeWiring;
import graphql.schema.idl.SchemaGenerator;
import graphql.schema.idl.SchemaParser;
import graphql.schema.idl.TypeDefinitionRegistry;
import graphql.schema.idl.errors.SchemaProblem;
import graphql.schema.validation.InvalidSchemaException;
import io.micronaut.graphql.annotation.GraphQLName;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.Element;
import io.micronaut.inject.ast.ElementQuery;
import io.micronaut.inject.ast.EnumConstantElement;
import io.micronaut.inject.ast.EnumElement;
import io.micronaut.inject.ast.FieldElement;
import io.micronaut.inject.ast.MethodElement;
import io.micronaut.inject.ast.ParameterElement;
import io.micronaut.inject.ast.PropertyElement;
import io.micronaut.inject.visitor.VisitorContext;
import org.jspecify.annotations.Nullable;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Checks resolver methods, and the Java types they return and take, against the schema.
 * Every mismatch fails the build, reported on the Java element that causes it, if any. A message
 * about an SDL definition starts with where it is defined, as {@code path:line:column: }, the path
 * being the classpath path of the SDL file, such as {@code graphql/schema.graphqls}.
 *
 * @since 6.0.0
 */
final class SchemaValidator {

    private static final Set<String> INTEGRAL = Set.of(
            "int", "long", "short", "byte",
            "java.lang.Integer", "java.lang.Long", "java.lang.Short", "java.lang.Byte",
            "java.math.BigInteger", "java.util.OptionalInt", "java.util.OptionalLong");
    private static final Set<String> FLOATING = Set.of(
            "float", "double", "java.lang.Float", "java.lang.Double", "java.math.BigDecimal", "java.lang.Number",
            "java.util.OptionalDouble");
    private static final Set<String> BOOLEAN = Set.of("boolean", "java.lang.Boolean");
    private static final Set<String> BUILT_IN_SCALARS = Set.of("String", "Int", "Float", "Boolean", "ID");
    /**
     * The packages of the platform and of the language runtimes, those of the runtime's
     * {@code ClassNameTypeResolver}.
     */
    private static final List<String> PLATFORM_PACKAGES = List.of("java.", "javax.", "jdk.", "sun.", "kotlin.", "groovy.", "scala.");

    private final VisitorContext context;
    private final SchemaFiles files;
    private final List<ResolverBinding> bindings;
    private final Set<String> checkedOutputs = new HashSet<>();
    private final Set<String> checkedInputs = new HashSet<>();
    private final Set<String> checkedEnums = new HashSet<>();
    /**
     * The Java constant that each schema enum value this module binds is bound to, as
     * {@code Enum.VALUE=CONSTANT}, renamed or not, which the runtime and the modules that depend
     * on this one read.
     */
    private final Set<String> enumValues = new LinkedHashSet<>();
    private final Set<String> constructedInputs = new TreeSet<>();
    /**
     * The object types that each class is bound to, by binary class name.
     */
    private final Map<String, ObjectBinding> objectBindings = new TreeMap<>();
    /**
     * For each schema enum, the Java constant each of its values is bound to, with what binds it.
     */
    private final Map<String, Map<String, List<EnumBinding>>> enumConstants = new HashMap<>();
    /**
     * The mismatches found, reported once the whole module is checked: a check that cannot finish
     * in this round, because a type is not generated yet, reports nothing.
     */
    private final List<Problem> problems = new ArrayList<>();
    /**
     * The Java property that each field of an object type that no resolver method resolves is
     * read from, by the class it is read from and the name of the field, as {@code class#field}:
     * the runtime reads the property by this name rather than by the GraphQL name its
     * introspection gives it, which the annotation processors of the module that compiled the
     * class decided. A class names the property of a field the same way whatever type it is
     * checked against, so the type is not part of the key.
     */
    private final Map<String, String> fieldProperties = new LinkedHashMap<>();
    /**
     * The fields of a class read from properties of different names.
     */
    private final Set<String> ambiguousFields = new HashSet<>();
    /**
     * The constructor parameter or writable property that each field of an input object type
     * sets, by GraphQL input type, the class it builds, and the name of the field, as
     * {@code inputType|class#field}: the runtime sets it from the field of this name rather than
     * of the GraphQL name its introspection gives it.
     */
    private final Map<String, String> inputProperties = new LinkedHashMap<>();
    /**
     * The input fields of an input type and class that set constructor parameters or properties
     * of different names.
     */
    private final Set<String> ambiguousInputs = new HashSet<>();
    private TypeDefinitionRegistry registry;
    private Map<String, String> rootTypes;
    private Set<String> resolvedFields;

    /**
     * @param context  the visitor context
     * @param files    the SDL files
     * @param bindings the resolver methods of the compilation
     */
    SchemaValidator(VisitorContext context, SchemaFiles files, List<ResolverBinding> bindings) {
        this.context = context;
        this.files = files;
        this.bindings = bindings;
    }

    void validate() {
        registry = parse();
        if (registry == null) {
            return;
        }
        rootTypes = rootTypes(registry);
        Set<String> external = externalCoordinates();
        resolvedFields = new HashSet<>(external);
        for (ResolverBinding binding : bindings) {
            String typeName = binding.schemaTypeName(rootTypes);
            if (typeName != null) {
                resolvedFields.add(typeName + "." + binding.fieldName());
            }
        }
        Map<String, ResolverBinding> bound = new HashMap<>();
        for (ResolverBinding binding : bindings) {
            String typeName = binding.schemaTypeName(rootTypes);
            if (typeName == null) {
                fail("The schema has no " + binding.typeName() + " type for " + describe(binding.method())
                        + " to resolve a field of", binding.method());
                continue;
            }
            String coordinate = typeName + "." + binding.fieldName();
            ResolverBinding previous = bound.put(coordinate, binding);
            if (previous != null) {
                fail("The field " + coordinate + " is already resolved by " + describe(previous.method()), binding.method(),
                        fields(typeName).get(binding.fieldName()));
                continue;
            }
            if (external.contains(coordinate)) {
                fail("The field " + coordinate + " is already resolved by a resolver method of a dependency", binding.method(),
                        fields(typeName).get(binding.fieldName()));
                continue;
            }
            validate(binding);
        }
        checkRootFields();
    }

    /**
     * Reports the mismatches found by {@link #validate()} as compilation errors.
     */
    void report() {
        for (Problem problem : problems) {
            context.fail(problem.message(), problem.element());
        }
    }

    private void fail(String message, @Nullable Element element) {
        problems.add(new Problem(message, element));
    }

    /**
     * Records a mismatch that concerns an SDL definition, with where it is defined.
     *
     * @param message    the message
     * @param element    the Java element that causes it, or {@code null} when only the SDL does
     * @param definition the SDL definition
     */
    private void fail(String message, @Nullable Element element, @Nullable Node<?> definition) {
        fail(location(definition != null ? definition.getSourceLocation() : null) + message, element);
    }

    /**
     * @param location where an SDL definition or error is
     * @return the location, as {@code path:line:column: }, or nothing when it is not known
     */
    static String location(@Nullable SourceLocation location) {
        if (location == null || location.getLine() < 1) {
            return "";
        }
        String source = location.getSourceName();
        return (source != null ? source + ":" : "") + location.getLine() + ":" + location.getColumn() + ": ";
    }

    /**
     * @return the Kotlin classes of the input types that are built through a constructor with
     * parameters, whose constructors a native image must register: the runtime looks up the
     * synthetic constructor of a Kotlin class that applies default arguments. Other classes are
     * built through bean introspection alone
     */
    Set<String> constructedInputs() {
        return constructedInputs;
    }

    /**
     * @return whether the class is compiled from Kotlin: by KSP, or by kapt, whose stubs javac
     * compiles
     */
    private boolean isKotlin(ClassElement type) {
        return switch (context.getLanguage()) {
            case KOTLIN -> true;
            case JAVA -> KaptStubs.isKotlin(type.getNativeType());
            // a Kotlin class from a library that a Groovy resolver takes
            case GROOVY -> GroovyClasses.isKotlin(type.getNativeType());
            default -> false;
        };
    }

    /**
     * @return the enum values and their Java constant names, as
     * {@code Enum.VALUE=CONSTANT} lines
     */
    Set<String> enumValues() {
        return enumValues;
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
     * @return the Java property that each field of an object type that no resolver method
     * resolves is read from, for each class it is read from, as {@code class#field=property}
     * lines
     */
    Set<String> fieldProperties() {
        Set<String> lines = new LinkedHashSet<>();
        fieldProperties.forEach((key, property) -> {
            if (!ambiguousFields.contains(key)) {
                lines.add(key + "=" + property);
            }
        });
        return lines;
    }

    /**
     * @return the constructor parameter or writable property that each field of an input object
     * type sets, for each input type and class it builds, as {@code inputType|class#field=property}
     * lines
     */
    Set<String> inputProperties() {
        Set<String> lines = new LinkedHashSet<>();
        inputProperties.forEach((key, property) -> {
            if (!ambiguousInputs.contains(key)) {
                lines.add(key + "=" + property);
            }
        });
        return lines;
    }

    private void setFrom(String inputTypeName, ClassElement type, String field, String property) {
        String key = inputTypeName + "|" + type.getName() + "#" + field;
        String previous = inputProperties.putIfAbsent(key, property);
        if (previous != null && !previous.equals(property)) {
            ambiguousInputs.add(key);
        }
    }

    private void readFrom(ClassElement type, String field, String property) {
        String key = type.getName() + "#" + field;
        String previous = fieldProperties.putIfAbsent(key, property);
        if (previous != null && !previous.equals(property)) {
            ambiguousFields.add(key);
        }
    }

    private @Nullable TypeDefinitionRegistry parse() {
        TypeDefinitionRegistry parsed = new TypeDefinitionRegistry();
        SchemaParser parser = new SchemaParser();
        List<TypeDefinitionRegistry> parsedFiles = new ArrayList<>();
        for (SchemaFiles.Fragment file : files.allFiles()) {
            try {
                // named after the file, so that the locations of its definitions and errors name it
                parsedFiles.add(parser.parse(MultiSourceReader.newMultiSourceReader().string(file.content(), file.path()).build()));
            } catch (SchemaProblem e) {
                fail(e.getErrors(), "The GraphQL schema file " + file.path()
                        + (file.module().equals(SchemaFiles.THIS_MODULE) ? "" : " of " + file.module()) + " is invalid: ");
                return null;
            }
        }
        if (!checkModules(files.allFiles(), parsedFiles)) {
            return null;
        }
        for (TypeDefinitionRegistry file : parsedFiles) {
            try {
                parsed.merge(file);
            } catch (SchemaProblem e) {
                fail(e.getErrors(), "The GraphQL schema is invalid: ");
                return null;
            }
        }
        try {
            new SchemaGenerator().makeExecutableSchema(parsed, RuntimeWiring.MOCKED_WIRING);
        } catch (SchemaProblem e) {
            fail(e.getErrors(), "The GraphQL schema is invalid: ");
            return null;
        } catch (InvalidSchemaException e) {
            // the rules of the built schema, such as that a default value suits its type, which have no SDL location
            fail("The GraphQL schema is invalid: " + e.getMessage(), null);
            return null;
        }
        return parsed;
    }

    /**
     * Checks that no two modules define the same type, schema definition or field. Each module is
     * compiled apart, so a type that two modules define is checked against neither: one defines it,
     * and the others extend it.
     *
     * @return whether the modules are compatible
     */
    private boolean checkModules(List<SchemaFiles.Fragment> fragments, List<TypeDefinitionRegistry> registries) {
        Map<String, Definition> types = new HashMap<>();
        Map<String, Definition> fields = new HashMap<>();
        Definition schemaDefinition = null;
        boolean compatible = true;
        for (int i = 0; i < fragments.size(); i++) {
            SchemaFiles.Fragment fragment = fragments.get(i);
            TypeDefinitionRegistry file = registries.get(i);
            if (file.schemaDefinition().isPresent()) {
                Definition definition = new Definition(fragment, file.schemaDefinition().get());
                if (schemaDefinition != null && !schemaDefinition.fragment().module().equals(fragment.module())) {
                    fail("The GraphQL schema definition is declared both by " + where(schemaDefinition) + " and by " + where(definition)
                            + ". Declare it in one module, and add operation types in the others with 'extend schema'", null,
                            definition.node());
                    compatible = false;
                }
                schemaDefinition = definition;
            }
            for (TypeDefinition<?> type : file.types().values()) {
                compatible &= checkModule(types, type.getName(), new Definition(fragment, type), "type " + type.getName(),
                        ". Define each type in one module, and add to it in the others with 'extend " + kind(type) + "'");
                compatible &= checkFields(fields, type, fragment);
            }
            for (TypeDefinition<?> scalar : file.scalars().values()) {
                if (!BUILT_IN_SCALARS.contains(scalar.getName()) && scalar.getSourceLocation() != null) {
                    compatible &= checkModule(types, scalar.getName(), new Definition(fragment, scalar), "scalar " + scalar.getName(),
                            ". Declare each scalar in one module");
                }
            }
            for (List<? extends TypeDefinition<?>> extensions : List.of(
                    file.objectTypeExtensions().values().stream().flatMap(List::stream).toList(),
                    file.interfaceTypeExtensions().values().stream().flatMap(List::stream).toList())) {
                for (TypeDefinition<?> extension : extensions) {
                    compatible &= checkFields(fields, extension, fragment);
                }
            }
        }
        return compatible;
    }

    private boolean checkFields(Map<String, Definition> fields, TypeDefinition<?> type, SchemaFiles.Fragment fragment) {
        List<FieldDefinition> definitions = type instanceof ObjectTypeDefinition object ? object.getFieldDefinitions()
                : type instanceof InterfaceTypeDefinition object ? object.getFieldDefinitions() : List.of();
        boolean compatible = true;
        for (FieldDefinition field : definitions) {
            String coordinate = type.getName() + "." + field.getName();
            compatible &= checkModule(fields, coordinate, new Definition(fragment, field), "field " + coordinate,
                    ". Define each field in one module");
        }
        return compatible;
    }

    private boolean checkModule(Map<String, Definition> defined, String name, Definition definition, String what, String advice) {
        Definition previous = defined.putIfAbsent(name, definition);
        if (previous != null && !previous.fragment().module().equals(definition.fragment().module())) {
            fail("The GraphQL " + what + " is defined both by " + where(previous) + " and by " + where(definition) + advice, null,
                    definition.node());
            return false;
        }
        return true;
    }

    /**
     * @return the module that has the definition, and where it is, as {@code path:line:column}
     */
    private static String where(Definition definition) {
        SourceLocation location = definition.node().getSourceLocation();
        String path = definition.fragment().path();
        return definition.fragment().module() + ", in " + path
                + (location != null && location.getLine() > 0 ? ":" + location.getLine() + ":" + location.getColumn() : "");
    }

    private static String kind(TypeDefinition<?> type) {
        return switch (type) {
            case InterfaceTypeDefinition ignored -> "interface";
            case UnionTypeDefinition ignored -> "union";
            case EnumTypeDefinition ignored -> "enum";
            case InputObjectTypeDefinition ignored -> "input";
            default -> "type";
        };
    }

    /**
     * Records the errors that GraphQL Java finds in the SDL, each with where it is. They concern
     * the SDL alone, so they are reported on no Java element.
     */
    private void fail(List<GraphQLError> errors, String prefix) {
        for (GraphQLError error : errors) {
            List<SourceLocation> locations = error.getLocations();
            fail(location(locations == null || locations.isEmpty() ? null : locations.get(0)) + prefix + error.getMessage(), null);
        }
    }

    /**
     * The root type of each operation kind: those a schema definition and its extensions name,
     * or else the types with the conventional names.
     */
    static Map<String, String> rootTypes(TypeDefinitionRegistry registry) {
        Map<String, String> roots = new LinkedHashMap<>();
        if (registry.schemaDefinition().isPresent()) {
            for (OperationTypeDefinition operation : registry.schemaDefinition().get().getOperationTypeDefinitions()) {
                roots.put(operation.getName(), operation.getTypeName().getName());
            }
        } else {
            for (Map.Entry<String, String> root : Map.of("query", "Query", "mutation", "Mutation", "subscription", "Subscription").entrySet()) {
                if (registry.getTypeOrNull(root.getValue()) != null) {
                    roots.put(root.getKey(), root.getValue());
                }
            }
        }
        // an extension adds operation types, to a schema definition or to the implicit one
        registry.getSchemaExtensionDefinitions().forEach(extension -> {
            for (OperationTypeDefinition operation : extension.getOperationTypeDefinitions()) {
                roots.put(operation.getName(), operation.getTypeName().getName());
            }
        });
        return roots;
    }

    /**
     * Fails for a field that the resolver methods of two dependencies resolve, which the runtime
     * would reject.
     *
     * @return the fields the resolver methods of the classpath's dependencies resolve
     */
    private Set<String> externalCoordinates() {
        Map<String, Set<String>> resolved = new LinkedHashMap<>();
        files.externalBindings().forEach((coordinate, modules) -> {
            String field = coordinate;
            if (coordinate.startsWith("@")) {
                int dot = coordinate.indexOf('.');
                String root = rootTypes.get(coordinate.substring(1, dot));
                field = root == null ? null : root + coordinate.substring(dot);
            }
            if (field != null) {
                resolved.computeIfAbsent(field, f -> new TreeSet<>()).addAll(modules);
            }
        });
        resolved.forEach((coordinate, modules) -> {
            if (modules.size() > 1) {
                int dot = coordinate.indexOf('.');
                fail("The field " + coordinate + " is resolved by resolver methods of " + String.join(" and of ", modules)
                        + ": resolve it in one module", null, fields(coordinate.substring(0, dot)).get(coordinate.substring(dot + 1)));
            }
        });
        return resolved.keySet();
    }

    private void validate(ResolverBinding binding) {
        String typeName = binding.schemaTypeName(rootTypes);
        String coordinate = typeName + "." + binding.fieldName();
        MethodElement method = binding.method();
        TypeDefinition<?> type = registry.getTypeOrNull(typeName);
        if (!(type instanceof ObjectTypeDefinition)) {
            // the type, if any, that has the name but is not an object type
            fail(binding.kind() == ResolverBinding.Kind.FIELD
                    ? "The schema has no object type " + typeName + " for the @Source type " + binding.sourceType().getName()
                    + ". Name the type with @GraphQLName, or set @Field(type = ...)"
                    : "The schema has no " + binding.typeName() + " type for the field " + binding.fieldName(), method, type);
            return;
        }
        FieldDefinition field = fields(typeName).get(binding.fieldName());
        if (field == null) {
            fail("The schema has no field " + coordinate + " for " + describe(method) + " to resolve", method, type);
            return;
        }
        Map<String, InputValueDefinition> arguments = new LinkedHashMap<>();
        for (InputValueDefinition argument : field.getInputValueDefinitions()) {
            arguments.put(argument.getName(), argument);
        }
        for (ResolverBinding.ArgumentBinding argument : binding.arguments()) {
            InputValueDefinition definition = arguments.get(argument.name());
            ParameterElement parameter = argument.parameter();
            if (definition == null) {
                fail("The field " + coordinate + " has no argument " + argument.name()
                        + (arguments.isEmpty() ? "" : ". Its arguments are " + String.join(", ", arguments.keySet())), parameter, field);
                continue;
            }
            Type<?> schemaType = definition.getType();
            if (definition.getDefaultValue() != null && !(definition.getDefaultValue() instanceof NullValue)
                    && !(schemaType instanceof NonNullType)
                    && parameter.getType().isPrimitive() && !parameter.getType().isArray()) {
                // the runtime binds the default value for an explicit null, as for a non-null argument;
                // a default of null is no value for a primitive, which an omitted argument would leave null
                schemaType = NonNullType.newNonNullType(schemaType).build();
            }
            checkInput(schemaType, parameter.getGenericType(),
                    parameter, definition, "The argument " + coordinate + "(" + argument.name() + ")");
        }
        checkResult(binding, field, coordinate);
    }

    private void checkResult(ResolverBinding binding, FieldDefinition field, String coordinate) {
        MethodElement method = binding.method();
        ClassElement type = method.isSuspend()
                ? JavaTypes.unwrapSuspendResult(method)
                : method.getGenericReturnType();
        // The Java signature of a suspend function returns a nullable Object, whatever the function returns
        boolean nullable = method.isSuspend() ? JavaTypes.isNullableSuspendResult(method, type) : JavaTypes.isNullable(method, type);
        if (binding.kind() == ResolverBinding.Kind.SUBSCRIPTION) {
            type = JavaTypes.elementType(type);
            nullable = false;
        }
        if (JavaTypes.isSingle(type)) {
            type = GraphQLApiVisitor.unwrapSingle(type);
            // a stage declared non-null can still complete with null
            nullable = nullable || JavaTypes.isNullableType(type);
        }
        if (binding.batched()) {
            List<ClassElement> arguments = JavaTypes.typeArguments(type);
            if (JavaTypes.isMap(type)) {
                type = arguments.size() > 1 ? arguments.get(1) : ClassElement.of(Object.class);
            } else {
                type = JavaTypes.elementType(type);
            }
            // the value of each parent, as in Map<Book, @Nullable Author> or List<@Nullable Author>
            nullable = nullable || JavaTypes.isNullableType(type);
        }
        if (type.getName().equals(JavaTypes.DATA_FETCHER_RESULT)) {
            type = JavaTypes.elementType(type);
            nullable = nullable || JavaTypes.isNullableType(type);
        }
        if (type.getName().equals(JavaTypes.OPTIONAL)) {
            type = JavaTypes.elementType(type);
            nullable = true;
        } else if (type.getName().equals(JavaTypes.OPTIONAL_INT)) {
            type = ClassElement.of(int.class);
            nullable = true;
        } else if (type.getName().equals(JavaTypes.OPTIONAL_LONG)) {
            type = ClassElement.of(long.class);
            nullable = true;
        } else if (type.getName().equals(JavaTypes.OPTIONAL_DOUBLE)) {
            type = ClassElement.of(double.class);
            nullable = true;
        }
        if (type.getName().equals("void") || type.getName().equals("java.lang.Void") || type.getName().equals("kotlin.Unit")) {
            fail("The resolver of " + coordinate + " returns no value", method, field);
            return;
        }
        checkOutput(field.getType(), type, nullable, method, field, "The field " + coordinate);
    }

    private void checkRootFields() {
        for (Map.Entry<String, String> root : rootTypes.entrySet()) {
            String typeName = root.getValue();
            if (!(registry.getTypeOrNull(typeName) instanceof ObjectTypeDefinition)) {
                continue;
            }
            String annotation = "@" + Character.toUpperCase(root.getKey().charAt(0)) + root.getKey().substring(1);
            for (FieldDefinition field : fields(typeName).values()) {
                String fieldName = field.getName();
                if (!resolvedFields.contains(typeName + "." + fieldName)) {
                    // only the SDL has the field, so no Java element causes the error
                    fail("No resolver method resolves the field " + typeName + "." + fieldName
                            + ". Add a " + annotation + " method named " + fieldName + " to a @GraphQLApi bean", null, field);
                }
            }
        }
    }

    /**
     * @param definition the SDL definition of the field, for messages
     */
    private void checkOutput(Type<?> schemaType, ClassElement type, boolean nullable, Element at, Node<?> definition, String what) {
        if (schemaType instanceof NonNullType nonNull) {
            if (nullable) {
                fail(what + " is non-null in the schema, but " + type.getName() + " is declared nullable", at, definition);
                return;
            }
            checkOutput(nonNull.getType(), type, false, at, definition, what);
            return;
        }
        if (JavaTypes.isUntyped(type)) {
            return;
        }
        if (schemaType instanceof ListType list) {
            if (!JavaTypes.isCollection(type) && !JavaTypes.isMulti(type)) {
                fail(what + " is a list in the schema, but " + type.getName() + " is not a collection", at, definition);
                return;
            }
            ClassElement element = JavaTypes.elementType(type);
            boolean elementNullable = JavaTypes.isNullableType(element);
            if (element.getName().equals(JavaTypes.DATA_FETCHER_RESULT)) {
                element = JavaTypes.elementType(element);
                elementNullable = elementNullable || JavaTypes.isNullableType(element);
            }
            checkOutput(list.getType(), element, elementNullable, at, definition, what + " element");
            return;
        }
        String name = ((TypeName) schemaType).getName();
        TypeDefinition<?> typeDefinition = registry.getTypeOrNull(name);
        if (JavaTypes.isMulti(type)) {
            // a publisher of several values gives a field that is not a list only its first value,
            // even a custom scalar's, which a collection can fill
            fail(what + " is not a list in the schema, but " + type.getName() + " publishes several values", at, definition);
            return;
        }
        if (JavaTypes.isCollection(type)
                && (!(typeDefinition instanceof ScalarTypeDefinition) || BUILT_IN_SCALARS.contains(name))) {
            fail(what + " is not a list in the schema, but " + type.getName() + " is a collection", at, definition);
            return;
        }
        if (typeDefinition instanceof ScalarTypeDefinition) {
            checkScalar(name, type, at, definition, what);
        } else if (typeDefinition instanceof EnumTypeDefinition enumType) {
            checkEnum(enumType, type, at, definition, what);
        } else if (typeDefinition instanceof ObjectTypeDefinition) {
            checkObject(name, type);
        } else if (typeDefinition instanceof UnionTypeDefinition || typeDefinition instanceof InterfaceTypeDefinition) {
            checkAbstract(typeDefinition, type, at, definition, what);
        }
    }

    private static Map<String, List<PropertyElement>> restrictedProperties(ClassElement type) {
        Map<String, List<PropertyElement>> restricted = new HashMap<>();
        for (PropertyElement property : JavaTypes.beanProperties(type)) {
            if (!JavaTypes.isIgnoredOutput(property) && !property.isWriteOnly() && JavaTypes.hasAccessAnnotation(property)) {
                restricted.computeIfAbsent(JavaTypes.graphQLName(property, property.getName()), name -> new ArrayList<>()).add(property);
            }
        }
        return restricted;
    }

    /**
     * @return the components of a record that have an access annotation, by the field each is
     * named for, every one of them, unlike {@link #recordComponents}, which finds the one that
     * the fetcher reads: a component that has a bean property is left to the property
     */
    private static Map<String, List<MethodElement>> restrictedComponents(ClassElement type) {
        if (!type.isRecord()) {
            return Map.of();
        }
        Set<String> properties = new HashSet<>();
        JavaTypes.beanProperties(type).forEach(property -> properties.add(property.getName()));
        Map<String, List<MethodElement>> restricted = new HashMap<>();
        for (FieldElement component : type.getEnclosedElements(ElementQuery.ALL_FIELDS.onlyInstance().onlyDeclared())) {
            String javaName = component.getName();
            if (properties.contains(javaName)) {
                continue;
            }
            type.getEnclosedElements(ElementQuery.ALL_METHODS.onlyInstance().onlyAccessible().named(javaName))
                    .stream()
                    .filter(method -> method.getParameters().length == 0)
                    .findFirst()
                    .filter(accessor -> !JavaTypes.isIgnoredOutput(accessor) && !JavaTypes.isIgnoredOutput(component))
                    .filter(accessor -> hasAccessAnnotation(type, accessor))
                    .ifPresent(accessor -> restricted.computeIfAbsent(
                            JavaTypes.graphQLName(accessor, JavaTypes.graphQLName(component, javaName)), name -> new ArrayList<>())
                            .add(accessor));
        }
        return restricted;
    }

    /**
     * Finds what the fetcher reads for a field that a property or a record component is named
     * for: the introspection reads it by the name that {@code @GraphQLName} gives it only if it
     * includes it, and carries the name, as an introspection generated without annotation
     * metadata does for its constructor's parameters only. Without that, the fetcher reads the
     * property whose Java name is the field's, if there is one. The build fails when the type's
     * own introspection does not read it and no such property exists, and a warning is given when
     * the type has no introspection of its own, as another class may introspect it with
     * {@code @Introspected(classes = ...)}, which the processor cannot see.
     *
     * @return the element whose value the field has, or {@code null} if the build failed
     */
    private @Nullable Element readable(String coordinate, FieldDefinition field, String javaName, Element element, ClassElement type,
                                       boolean introspected, boolean metadata, Set<String> includes, Set<String> excludes) {
        boolean included = introspected && (metadata || constructorNames(type, javaName, field.getName()))
                && !excludes.contains(javaName) && (includes.isEmpty() || includes.contains(javaName));
        if (javaName.equals(field.getName()) || included) {
            return element;
        }
        PropertyElement byName = javaProperty(type, field.getName());
        String renamed = byName != null && introspected ? introspectedName(type, byName, metadata, includes, excludes) : null;
        if (renamed != null && !renamed.equals(byName.getName())) {
            // the introspection reads it by its other name, and blocks its name in Java
            fail("The field " + coordinate + " reads the property " + javaName + " of " + type.getName() + ", which @GraphQLName"
                    + " names " + field.getName() + ", but a property is read by that name only through bean introspection, and"
                    + " the introspection of " + type.getName() + " names the property " + byName.getName()
                    + " of that name in Java " + renamed + ", so the field is always null", element, field);
            return null;
        }
        if (byName != null) {
            return byName;
        }
        // a precompiled generic record seen from Groovy has no bean properties, only its accessors
        MethodElement byAccessor = recordAccessor(type, field.getName(), introspected, metadata, includes, excludes);
        if (byAccessor != null) {
            return byAccessor;
        }
        String reads = "The field " + coordinate + " reads the property " + javaName + " of " + type.getName()
                + ", which @GraphQLName names " + field.getName() + ", but a property is read by that name only through"
                + " bean introspection, and ";
        if (introspected) {
            fail(reads + "the introspection of " + type.getName() + (metadata ? " does not include the property"
                    : " is generated without annotation metadata"), element, field);
            return null;
        }
        context.warn(reads + type.getName() + " is not annotated with @Introspected or @Serdeable: unless another"
                + " class introspects it, with @Introspected(classes = ...), the field is always null", element);
        return element;
    }

    private void checkObject(String typeName, ClassElement type) {
        if (JavaTypes.isMap(type) || !checkedOutputs.add(typeName + "|" + type.getName())) {
            return;
        }
        if (!isPlatformType(type)) {
            objectBindings.computeIfAbsent(type.getName(), name -> new ObjectBinding(objectType(type),
                    !type.getDeclaredGenericPlaceholders().isEmpty(), new TreeSet<>())).types().add(typeName);
        }
        Map<String, PropertyElement> ambiguous = new HashMap<>();
        Map<String, PropertyElement> properties = properties(type, ambiguous);
        Map<String, MethodElement> components = null;
        Map<String, MethodElement> ambiguousComponents = new HashMap<>();
        // the default property fetcher checks access annotations only through bean introspection
        boolean introspected = type.hasStereotype(JavaTypes.INTROSPECTED);
        if (!introspected && JavaTypes.hasAccessAnnotation(type)) {
            fail(accessNotChecked(type.getName(), type), type);
        }
        // an introspection generated without annotation metadata carries no access annotation
        boolean metadata = type.booleanValue(JavaTypes.INTROSPECTED, "annotationMetadata").orElse(true);
        if (introspected && !metadata && JavaTypes.hasAccessAnnotation(type)) {
            fail(accessNotCarried(type.getName(), type, "is generated without annotation metadata"), type);
        }
        Set<String> includes = Set.of(type.stringValues(JavaTypes.INTROSPECTED, "includes"));
        Set<String> excludes = Set.of(type.stringValues(JavaTypes.INTROSPECTED, "excludes"));
        // the readable properties with an access annotation, by the field each is named for,
        // shadowed ones too, found once for the fields that @Field methods resolve
        Map<String, List<PropertyElement>> restricted = null;
        Map<String, List<MethodElement>> restrictedComponents = Map.of();
        for (FieldDefinition field : fields(typeName).values()) {
            String coordinate = typeName + "." + field.getName();
            PropertyElement property = properties.get(field.getName());
            if (property == null && components == null) {
                components = recordComponents(type, ambiguousComponents);
            }
            MethodElement accessor = property == null ? components.get(field.getName()) : null;
            if (resolvedFields.contains(coordinate)) {
                if (restricted == null) {
                    restricted = restrictedProperties(type);
                    restrictedComponents = restrictedComponents(type);
                }
                // every property and component named for the field, not only the one the fetcher
                // would read: none of them is read for it
                for (PropertyElement named : restricted.getOrDefault(field.getName(), List.of())) {
                    fail("The property " + named.getName() + " of " + type.getName() + " has an access annotation,"
                            + " which has no effect, as a @Field method resolves the field " + coordinate + ". Annotate the"
                            + " method instead", named, field);
                }
                for (MethodElement named : restrictedComponents.getOrDefault(field.getName(), List.of())) {
                    fail("The component " + named.getName() + " of " + type.getName() + " has an access annotation,"
                            + " which has no effect, as a @Field method resolves the field " + coordinate + ". Annotate the"
                            + " method instead", named, field);
                }
                continue;
            }
            MethodElement otherComponent = ambiguousComponents.get(field.getName());
            if (accessor != null && otherComponent != null) {
                fail("The components " + accessor.getName() + " and " + otherComponent.getName() + " of " + type.getName()
                        + " are both named " + field.getName() + " with @GraphQLName, so which of them the field " + coordinate
                        + " reads would depend on their order: name only one of them for the field", otherComponent, field);
                continue;
            }
            PropertyElement other = ambiguous.get(field.getName());
            if (property != null && other != null) {
                fail("The properties " + property.getName() + " and " + other.getName() + " of " + type.getName()
                        + " are both named " + field.getName() + " with @GraphQLName, so which of them the field " + coordinate
                        + " reads would depend on their order: name only one of them for the field", other, field);
                continue;
            }
            if (property != null) {
                Element read = readable(coordinate, field, property.getName(), property, type, introspected, metadata, includes, excludes);
                if (read == null) {
                    continue;
                }
                // the property that @GraphQLName names for the field, which an introspection that
                // another class declares reads in place of the property of the field's name in Java
                PropertyElement named = !introspected && read != property ? property : null;
                property = (PropertyElement) read;
                if (JavaTypes.hasAccessAnnotation(property)) {
                    checkAccess("The property " + property.getName() + " of " + type.getName(), property.getName(), type,
                            introspected, metadata, includes, excludes, property, field);
                }
                if (named == null) {
                    checkValue(field, property.getGenericType(), property, coordinate);
                } else {
                    checkEither(field, property, property.getGenericType(), named, named.getGenericType(), type, coordinate);
                }
                readFrom(type, field.getName(), property.getName());
                continue;
            }
            if (accessor != null) {
                Element read = readable(coordinate, field, accessor.getName(), accessor, type, introspected, metadata, includes, excludes);
                if (read == null) {
                    continue;
                }
                // the accessor named for the field, which an introspection that another class declares
                // reads in place of the accessor of the field's name
                MethodElement named = null;
                if (read instanceof MethodElement byAccessor) {
                    // the accessor of the component of the field's name, which the fetcher reads instead
                    named = !introspected && byAccessor != accessor ? accessor : null;
                    accessor = byAccessor;
                }
                if (read instanceof PropertyElement byName) {
                    // the property of the field's name, which the fetcher reads instead
                    if (JavaTypes.hasAccessAnnotation(byName)) {
                        checkAccess("The property " + byName.getName() + " of " + type.getName(), byName.getName(), type,
                                introspected, metadata, includes, excludes, byName, field);
                    }
                    checkValue(field, byName.getGenericType(), byName, coordinate);
                    continue;
                }
                if (hasAccessAnnotation(type, accessor)) {
                    checkAccess("The component " + accessor.getName() + " of " + type.getName(), accessor.getName(), type,
                            introspected, metadata, includes, excludes, accessor, field);
                }
                if (named == null) {
                    checkValue(field, accessor.getGenericReturnType(), accessor, coordinate);
                } else {
                    checkEither(field, accessor, accessor.getGenericReturnType(), named, named.getGenericReturnType(), type, coordinate);
                }
                // the component, which the introspection of the record names as its accessor
                readFrom(type, field.getName(), accessor.getName());
                continue;
            }
            fail("No resolver method or property resolves the field " + coordinate + ": " + type.getName()
                    + " has no property " + field.getName() + ", and no @Field method resolves it", type, field);
        }
    }

    /**
     * Checks a field that the fetcher reads as the property of its name in Java, unless an
     * introspection that another class declares reads the property that {@code @GraphQLName}
     * names for it: the field is wrong only if neither fits it.
     */
    private void checkEither(FieldDefinition field, Element byName, ClassElement byNameType, Element named, ClassElement namedType,
                             ClassElement type, String coordinate) {
        Checked before = checked();
        checkValue(field, byNameType, byName, coordinate);
        if (problems.size() == before.problems()) {
            // the named element, which an introspection that another class declares reads, may
            // bind enum values that the runtime needs too. Whether it fits is checked on its own,
            // so that a conflict with the bindings of the element of the field's name is not taken
            // for a misfit: an element that fits is checked again with those bindings, as the
            // runtime may read either, and a value that the two bind to different constants is an error
            Checked fitting = checked();
            before.restore(this);
            checkValue(field, namedType, named, coordinate);
            boolean namedFits = problems.size() == before.problems();
            fitting.restore(this);
            if (namedFits) {
                checkValue(field, namedType, named, coordinate);
            }
            return;
        }
        before.restore(this);
        checkValue(field, namedType, named, coordinate);
        String kind = named instanceof MethodElement ? "the component " : "the property ";
        if (problems.size() == before.problems()) {
            context.warn("The field " + coordinate + " is read as " + kind + named.getName() + " of " + type.getName()
                    + ", which @GraphQLName names " + field.getName() + ", only if another class introspects " + type.getName()
                    + " with @Introspected(classes = ...): otherwise " + kind + byName.getName()
                    + " is read, which does not fit the field", byName);
        } else {
            // neither fits: the error is that of the element read without an introspection
            before.restore(this);
            checkValue(field, byNameType, byName, coordinate);
        }
    }

    /**
     * @return the name that a type's own introspection reads a property by, if the introspection
     * includes it and names it with {@code @GraphQLName}, of the property or, as without annotation
     * metadata, of the primary constructor's parameter of its name; otherwise {@code null}
     */
    private static @Nullable String introspectedName(ClassElement type, PropertyElement property, boolean metadata,
                                                     Set<String> includes, Set<String> excludes) {
        if (excludes.contains(property.getName()) || !includes.isEmpty() && !includes.contains(property.getName())) {
            return null;
        }
        if (metadata && property.hasAnnotation(GraphQLName.class)) {
            // the property's own @GraphQLName wins over its constructor parameter's, and an empty
            // one keeps its name in Java, as the fetcher reads it
            return property.stringValue(GraphQLName.class).filter(s -> !s.isEmpty()).orElse(null);
        }
        String name = constructorName(type, property.getName());
        return name.equals(property.getName()) ? null : name;
    }

    /**
     * @return what the checks of the output types have recorded so far, to restore after a check
     * of an element that the fetcher may not read
     */
    private Checked checked() {
        return new Checked(problems.size(), Set.copyOf(checkedOutputs), Set.copyOf(checkedEnums), Set.copyOf(enumValues),
                copy(enumConstants));
    }

    private static Map<String, Map<String, List<EnumBinding>>> copy(Map<String, Map<String, List<EnumBinding>>> constants) {
        Map<String, Map<String, List<EnumBinding>>> copy = new HashMap<>();
        constants.forEach((enumName, values) -> {
            Map<String, List<EnumBinding>> valuesCopy = new HashMap<>();
            values.forEach((value, bindings) -> valuesCopy.put(value, new ArrayList<>(bindings)));
            copy.put(enumName, valuesCopy);
        });
        return copy;
    }

    private void checkValue(FieldDefinition field, ClassElement valueType, Element element, String coordinate) {
        ClassElement type = valueType;
        boolean nullable = JavaTypes.isNullable(element, type);
        if (type.getName().equals(JavaTypes.DATA_FETCHER_RESULT)) {
            type = JavaTypes.elementType(type);
            nullable = nullable || JavaTypes.isNullableType(type);
        }
        if (type.getName().equals(JavaTypes.OPTIONAL)) {
            type = JavaTypes.elementType(type);
            nullable = true;
        } else if (type.getName().equals(JavaTypes.OPTIONAL_INT)) {
            type = ClassElement.of(int.class);
            nullable = true;
        } else if (type.getName().equals(JavaTypes.OPTIONAL_LONG)) {
            type = ClassElement.of(long.class);
            nullable = true;
        } else if (type.getName().equals(JavaTypes.OPTIONAL_DOUBLE)) {
            type = ClassElement.of(double.class);
            nullable = true;
        }
        checkOutput(field.getType(), type, nullable, element, field, "The field " + coordinate);
    }

    /**
     * The accessors of the components of a record that its bean properties lack, by their GraphQL
     * names: under Groovy, a precompiled generic record, such as {@code Connection<T>}, has no
     * bean properties, though the introspection that reads it at runtime has them. The components
     * are the record's instance fields, which a record has for its components only, rather than
     * the parameters of its primary constructor, which may be a {@code @Creator} factory. A
     * component is named and ignored as its property would be, and, as of properties, one that
     * {@code @GraphQLName} names for a field takes precedence over one whose Java name is the
     * field's, in whichever order the record declares them; of two that {@code @GraphQLName} names
     * for the same field, the second is put in {@code ambiguous}. A component that has a bean
     * property is left to the property, so that a component renamed or ignored there is not
     * found by its Java name.
     */
    private static Map<String, MethodElement> recordComponents(ClassElement type, Map<String, MethodElement> ambiguous) {
        if (!type.isRecord()) {
            return Map.of();
        }
        Set<String> resolved = new HashSet<>();
        JavaTypes.beanProperties(type).forEach(property -> resolved.add(property.getName()));
        Map<String, MethodElement> components = new HashMap<>();
        Map<String, MethodElement> plain = new HashMap<>();
        for (FieldElement component : type.getEnclosedElements(ElementQuery.ALL_FIELDS.onlyInstance().onlyDeclared())) {
            String javaName = component.getName();
            if (resolved.contains(javaName)) {
                continue;
            }
            MethodElement accessor = type.getEnclosedElements(ElementQuery.ALL_METHODS.onlyInstance().onlyAccessible().named(javaName))
                    .stream()
                    .filter(method -> method.getParameters().length == 0)
                    .findFirst()
                    .filter(method -> !JavaTypes.isIgnoredOutput(method) && !JavaTypes.isIgnoredOutput(component))
                    .orElse(null);
            if (accessor == null) {
                continue;
            }
            String name = JavaTypes.graphQLName(accessor, JavaTypes.graphQLName(component, javaName));
            if (!isNamed(accessor) && !isNamed(component)) {
                plain.putIfAbsent(name, accessor);
            } else if (components.putIfAbsent(name, accessor) != null) {
                ambiguous.putIfAbsent(name, accessor);
            }
        }
        plain.forEach(components::putIfAbsent);
        return components;
    }

    /**
     * @return whether {@code @GraphQLName} names the element
     */
    private static boolean isNamed(Element element) {
        return element.stringValue(GraphQLName.class).filter(value -> !value.isEmpty()).isPresent();
    }

    /**
     * Fails when the access annotation of a property or a record component would not be checked
     * as it is declared: the default property fetcher checks it only through bean introspection,
     * whose metadata must carry it.
     */
    private void checkAccess(String what, String javaName, ClassElement type, boolean introspected, boolean metadata,
                             Set<String> includes, Set<String> excludes, Element at, FieldDefinition field) {
        if (!introspected) {
            fail(accessNotChecked(what, type), at, field);
        } else if (!metadata) {
            fail(accessNotCarried(what, type, "is generated without annotation metadata"), at, field);
        } else if (excludes.contains(javaName) || !includes.isEmpty() && !includes.contains(javaName)) {
            fail(accessNotCarried(what, type, "does not include the property"), at, field);
        }
    }

    /**
     * @return whether the accessor of a record component, or the component itself, has an access
     * annotation: an annotation that targets fields only is on the component's field
     */
    private static boolean hasAccessAnnotation(ClassElement record, MethodElement accessor) {
        return JavaTypes.hasAccessAnnotation(accessor)
                || record.getEnclosedElements(ElementQuery.ALL_FIELDS.onlyInstance().onlyDeclared().named(accessor.getName())).stream()
                        .anyMatch(JavaTypes::hasAccessAnnotation);
    }

    /**
     * @return whether the parameter of the primary constructor that a property is set by names the
     * property for a field with {@code @GraphQLName}
     */
    private static boolean constructorNames(ClassElement type, String property, String field) {
        return type.getPrimaryConstructor().stream()
                .flatMap(constructor -> java.util.Arrays.stream(constructor.getParameters()))
                .anyMatch(parameter -> parameter.getName().equals(property)
                        && parameter.stringValue(GraphQLName.class).filter(field::equals).isPresent());
    }

    /**
     * @return the readable property of a class that has a name in Java, which the fetcher reads by
     * that name without bean introspection, or {@code null}
     */
    private static @Nullable PropertyElement javaProperty(ClassElement type, String name) {
        for (PropertyElement property : JavaTypes.beanProperties(type)) {
            if (property.getName().equals(name) && !JavaTypes.isIgnoredOutput(property) && !property.isWriteOnly()) {
                return property;
            }
        }
        return null;
    }

    /**
     * @return the accessor of the component of a record that has a name in Java, which the fetcher
     * reads by that name without bean introspection, unless it is ignored for output or the
     * introspection of the record names it for another field, with the {@code @GraphQLName} of the
     * accessor or the component, or only of the primary constructor's parameter when it is
     * generated without annotation metadata; or {@code null}
     */
    private static @Nullable MethodElement recordAccessor(ClassElement type, String name, boolean introspected, boolean metadata,
                                                          Set<String> includes, Set<String> excludes) {
        if (!type.isRecord()) {
            return null;
        }
        for (FieldElement component : type.getEnclosedElements(ElementQuery.ALL_FIELDS.onlyInstance().onlyDeclared().named(name))) {
            MethodElement accessor = type.getEnclosedElements(ElementQuery.ALL_METHODS.onlyInstance().onlyAccessible().named(name))
                    .stream()
                    .filter(method -> method.getParameters().length == 0)
                    .findFirst()
                    .orElse(null);
            if (accessor == null || JavaTypes.isIgnoredOutput(accessor) || JavaTypes.isIgnoredOutput(component)) {
                continue;
            }
            // a property that its introspection does not include, or a record with no introspection,
            // is read by its name in Java, whatever it is named
            boolean read = introspected && !excludes.contains(name) && (includes.isEmpty() || includes.contains(name));
            String alias = !read ? name
                    : metadata ? JavaTypes.graphQLName(accessor, JavaTypes.graphQLName(component, name))
                    : constructorName(type, name);
            if (alias.equals(name)) {
                return accessor;
            }
        }
        return null;
    }

    /**
     * @return the {@code @GraphQLName} of the primary constructor's parameter of a name, which an
     * introspection generated without annotation metadata keeps, or else the name
     */
    private static String constructorName(ClassElement type, String name) {
        return type.getPrimaryConstructor().stream()
                .flatMap(constructor -> java.util.Arrays.stream(constructor.getParameters()))
                .filter(parameter -> parameter.getName().equals(name))
                .findFirst()
                .map(parameter -> JavaTypes.graphQLName(parameter, name))
                .orElse(name);
    }

    private static String accessNotCarried(String what, ClassElement type, String reason) {
        return what + " has an access annotation, which cannot be checked, as the introspection of " + type.getName() + " "
                + reason + ": the property would be denied to every user. Introspect the type with its annotation metadata and"
                + " the property";
    }

    private static String accessNotChecked(String what, ClassElement type) {
        return what + " has an access annotation, which is checked only for a type whose properties are read through bean"
                + " introspection, but " + type.getName() + " is not annotated with @Introspected or @Serdeable";
    }

    /**
     * Checks the Java types that the values of a field of an interface or union type can have:
     * each maps to an object type of the schema, as the runtime resolves it, which is a possible
     * type of the field's type, and resolves the fields of that object type. They are the type
     * itself if it is concrete, the permitted subtypes of a sealed type, and the classes of the
     * type's package named after its possible types.
     */
    private void checkAbstract(TypeDefinition<?> abstractType, ClassElement type, Element at, Node<?> definition, String what) {
        if (JavaTypes.isMap(type) || !checkedOutputs.add(abstractType.getName() + "|" + type.getName())) {
            return;
        }
        Set<String> possibleTypes = possibleTypes(abstractType);
        String kind = abstractType instanceof UnionTypeDefinition ? "union" : "interface";
        Map<String, ClassElement> implementations = new LinkedHashMap<>();
        implementations(type, implementations);
        if (!type.isSealed() && (type.isInterface() || type.isAbstract())) {
            for (String possibleType : possibleTypes) {
                context.getClassElement(type.getPackageName() + "." + possibleType)
                        .filter(candidate -> candidate.isAssignable(type))
                        .ifPresent(candidate -> implementations(candidate, implementations));
            }
        }
        for (ClassElement implementation : implementations.values()) {
            String objectType = objectType(implementation);
            if (objectType == null) {
                fail(what + " has the " + kind + " type " + abstractType.getName() + ", but " + implementation.getName()
                        + ", which its values can be, maps to no object type of the schema, so GraphQL cannot tell the type of"
                        + " such a value. Name it after one of " + String.join(", ", new TreeSet<>(possibleTypes))
                        + ", or with @GraphQLName", at, definition);
            } else if (!possibleTypes.contains(objectType)) {
                fail(what + " has the " + kind + " type " + abstractType.getName() + ", but " + implementation.getName()
                        + ", which its values can be, maps to the type " + objectType + ", which "
                        + (abstractType instanceof UnionTypeDefinition ? "is not a member of the union " : "does not implement the interface ")
                        + abstractType.getName(), at, definition);
            } else {
                checkObject(objectType, implementation);
            }
        }
    }

    /**
     * Adds a type, if it is concrete, and the permitted subtypes of a sealed type.
     */
    private static void implementations(ClassElement type, Map<String, ClassElement> implementations) {
        if (type.isSealed()) {
            for (ClassElement subtype : type.getPermittedSubclasses()) {
                implementations(subtype, implementations);
            }
        }
        if (!type.isInterface() && !type.isAbstract()) {
            implementations.putIfAbsent(type.getName(), type);
        }
    }

    /**
     * @return the object type that the runtime resolves a value of the type to: the first object
     * type that the type, its superclasses or their interfaces are named after, skipping, as the
     * runtime's {@code ClassNameTypeResolver} does, the types of the platform and of the language
     * runtimes, such as {@code java.lang.Record}
     */
    private @Nullable String objectType(ClassElement type) {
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
     * @return the object types that a value of an interface or union type can have
     */
    private Set<String> possibleTypes(TypeDefinition<?> abstractType) {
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
     * @param definition the SDL definition of the argument or input field, for messages
     */
    private void checkInput(Type<?> schemaType, ClassElement type, Element at, Node<?> definition, String what) {
        ClassElement javaType = type;
        if (javaType.getName().equals(JavaTypes.OPTIONAL) || javaType.getName().equals(JavaTypes.INPUT_VALUE)) {
            javaType = JavaTypes.elementType(javaType);
        } else if (javaType.getName().equals(JavaTypes.OPTIONAL_INT)) {
            javaType = ClassElement.of(int.class);
        } else if (javaType.getName().equals(JavaTypes.OPTIONAL_LONG)) {
            javaType = ClassElement.of(long.class);
        } else if (javaType.getName().equals(JavaTypes.OPTIONAL_DOUBLE)) {
            javaType = ClassElement.of(double.class);
        }
        if (schemaType instanceof NonNullType nonNull) {
            checkInputValue(nonNull.getType(), javaType, at, definition, what);
            return;
        }
        if (javaType.isPrimitive() && !javaType.isArray()
                && !type.getName().equals(JavaTypes.OPTIONAL_INT)
                && !type.getName().equals(JavaTypes.OPTIONAL_LONG)
                && !type.getName().equals(JavaTypes.OPTIONAL_DOUBLE)) {
            fail(what + " is nullable in the schema, but bound to the primitive type " + javaType.getName()
                    + ". Use " + boxed(javaType.getName()) + ", or make the argument non-null", at, definition);
            return;
        }
        checkInputValue(schemaType, javaType, at, definition, what);
    }

    private void checkInputValue(Type<?> schemaType, ClassElement javaType, Element at, Node<?> definition, String what) {
        if (JavaTypes.isUntyped(javaType)) {
            return;
        }
        if (schemaType instanceof ListType list) {
            if (!JavaTypes.isCollection(javaType)) {
                fail(what + " is a list in the schema, but " + javaType.getName() + " is not a collection", at, definition);
                return;
            }
            checkInput(list.getType(), JavaTypes.elementType(javaType), at, definition, what + " element");
            return;
        }
        String name = ((TypeName) schemaType).getName();
        TypeDefinition<?> typeDefinition = registry.getTypeOrNull(name);
        if (JavaTypes.isCollection(javaType)
                && (!(typeDefinition instanceof ScalarTypeDefinition) || BUILT_IN_SCALARS.contains(name))) {
            // a collection class bound to a custom scalar is one value, which its coercer builds
            fail(what + " is not a list in the schema, but " + javaType.getName() + " is a collection", at, definition);
            return;
        }
        if (typeDefinition instanceof ScalarTypeDefinition) {
            checkScalar(name, javaType, at, definition, what);
        } else if (typeDefinition instanceof EnumTypeDefinition enumType) {
            checkEnum(enumType, javaType, at, definition, what);
        } else if (typeDefinition instanceof InputObjectTypeDefinition) {
            checkInputObject(name, javaType, at, definition, what);
        }
    }

    private void checkInputObject(String typeName, ClassElement type, Element at, Node<?> definition, String what) {
        if (JavaTypes.isMap(type) || !checkedInputs.add(typeName + "|" + type.getName())) {
            return;
        }
        if (!type.hasStereotype(JavaTypes.INTROSPECTED)) {
            fail(what + " has the input type " + typeName + ", which is built through bean introspection, but "
                    + type.getName() + " is not annotated with @Introspected or @Serdeable", at, definition);
            return;
        }
        Map<String, InputValueDefinition> fields = inputFields(typeName);
        Map<String, Element> targets = new LinkedHashMap<>();
        Map<String, ClassElement> targetTypes = new HashMap<>();
        Set<String> parameters = new HashSet<>();
        MethodElement constructor = type.getPrimaryConstructor().orElse(null);
        if (constructor != null) {
            if (constructor.getParameters().length > 0 && isKotlin(type)) {
                constructedInputs.add(type.getName());
            }
            for (ParameterElement parameter : constructor.getParameters()) {
                parameters.add(parameter.getName());
                if (JavaTypes.isIgnored(type, parameter.getName())) {
                    // not an input field: the runtime passes null, or InputValue.omitted()
                    // InputValue.omitted() is not null
                    boolean inputValue = parameter.getType().getName().equals(JavaTypes.INPUT_VALUE);
                    if (parameter.getType().isPrimitive() || !inputValue && JavaTypes.isNonNull(parameter, parameter.getGenericType())) {
                        fail("The constructor parameter " + parameter.getName() + " of " + type.getName() + " is ignored"
                                + " with @GraphQLIgnore, but the input type cannot be built without it. Make it nullable, or do"
                                + " not ignore it", parameter, registry.getTypeOrNull(typeName));
                    }
                    continue;
                }
                String name = JavaTypes.inputName(type, parameter);
                targets.put(name, parameter);
                targetTypes.put(name, parameter.getGenericType());
                if (!fields.containsKey(name)) {
                    fail("The constructor parameter " + parameter.getName() + " of " + type.getName()
                            + " has no field in the input type " + typeName, parameter, registry.getTypeOrNull(typeName));
                }
            }
        }
        for (PropertyElement property : JavaTypes.beanProperties(type)) {
            String name = JavaTypes.inputName(property, property.getName());
            // the runtime never sets an ignored property, nor one that a constructor parameter of the
            // same Java name sets, so an input field cannot bind to it
            if (!property.isReadOnly() && !parameters.contains(property.getName()) && !targets.containsKey(name)
                    && !JavaTypes.isIgnoredInput(property)) {
                targets.put(name, property);
                targetTypes.put(name, property.getGenericType());
            }
        }
        for (InputValueDefinition field : fields.values()) {
            Element target = targets.get(field.getName());
            if (target == null) {
                fail("The input type " + typeName + " has the field " + field.getName() + ", but " + type.getName()
                        + " has no constructor parameter or writable property named " + field.getName(), type, field);
                continue;
            }
            setFrom(typeName, type, field.getName(), target.getName());
            ClassElement targetType = targetTypes.get(field.getName());
            String inputField = "The input field " + typeName + "." + field.getName();
            checkDefaultValue(field, target, targetType, typeName, inputField);
            Type<?> schemaType = field.getType();
            if (field.getDefaultValue() != null && !(field.getDefaultValue() instanceof NullValue)
                    && !(schemaType instanceof NonNullType) && targetType.isPrimitive() && !targetType.isArray()) {
                // the runtime binds the default value for an explicit null, as for an argument; a
                // default of null is no value for a primitive
                schemaType = NonNullType.newNonNullType(schemaType).build();
            }
            checkInput(schemaType, targetType, target, field, inputField);
        }
    }

    /**
     * Checks the default value that {@code @Bindable(defaultValue = ...)}, or the
     * {@code @DefaultValue} of MicroProfile GraphQL, gives an input field against the default
     * value of the schema, which a schema file gives, as a generated schema does.
     */
    private void checkDefaultValue(InputValueDefinition field, Element target, ClassElement targetType, String typeName,
                                   String what) {
        String declared = JavaTypes.inputDefaultValue(target);
        Value<?> expected;
        String annotation;
        if (declared != null) {
            annotation = "@DefaultValue";
            try {
                expected = new Parser().parseValue(declared);
            } catch (RuntimeException e) {
                // the generated schema reports it
                return;
            }
        } else {
            String bindable = BindableDefaults.of(target);
            if (bindable == null) {
                return;
            }
            annotation = BindableDefaults.annotation(target);
            try {
                expected = BindableDefaults.toGraphQLValue(bindable, targetType, field.getType());
            } catch (IllegalArgumentException e) {
                fail(BindableDefaults.invalid(bindable, target, typeName + "." + field.getName(), field.getType(), e), target, field);
                return;
            }
        }
        Value<?> actual = field.getDefaultValue();
        if (actual == null) {
            fail(what + " has no default value in the schema, but the " + annotation + " of " + target.getName() + " gives it "
                    + AstPrinter.printAst(expected) + ". Give the field this default value in the schema file", target, field);
        } else if (!sameValue(expected, actual)) {
            fail(what + " has the default value " + AstPrinter.printAst(actual) + " in the schema, but the " + annotation + " of "
                    + target.getName() + " gives it " + AstPrinter.printAst(expected), target, field);
        }
    }

    /**
     * @return whether two constant GraphQL values are the same: the fields of an object in any
     * order, and a number whatever its notation
     */
    private static boolean sameValue(Value<?> left, Value<?> right) {
        if (left instanceof ObjectValue leftObject && right instanceof ObjectValue rightObject) {
            Map<String, Value<?>> fields = new HashMap<>();
            for (ObjectField field : rightObject.getObjectFields()) {
                fields.put(field.getName(), field.getValue());
            }
            if (fields.size() != leftObject.getObjectFields().size()) {
                return false;
            }
            for (ObjectField field : leftObject.getObjectFields()) {
                Value<?> other = fields.get(field.getName());
                if (other == null || !sameValue(field.getValue(), other)) {
                    return false;
                }
            }
            return true;
        }
        if (left instanceof ArrayValue leftArray && right instanceof ArrayValue rightArray) {
            List<Value> leftValues = leftArray.getValues();
            List<Value> rightValues = rightArray.getValues();
            if (leftValues.size() != rightValues.size()) {
                return false;
            }
            for (int i = 0; i < leftValues.size(); i++) {
                if (!sameValue(leftValues.get(i), rightValues.get(i))) {
                    return false;
                }
            }
            return true;
        }
        BigDecimal leftNumber = number(left);
        BigDecimal rightNumber = number(right);
        if (leftNumber != null && rightNumber != null) {
            return leftNumber.compareTo(rightNumber) == 0;
        }
        return AstPrinter.printAst(left).equals(AstPrinter.printAst(right));
    }

    private static @Nullable BigDecimal number(Value<?> value) {
        if (value instanceof IntValue intValue) {
            return new BigDecimal(intValue.getValue());
        }
        if (value instanceof FloatValue floatValue) {
            return floatValue.getValue();
        }
        return null;
    }

    private void checkEnum(EnumTypeDefinition enumType, ClassElement type, Element at, Node<?> definition, String what) {
        if (type.getName().equals("java.lang.String")) {
            return;
        }
        if (!type.isEnum()) {
            fail(what + " is the enum " + enumType.getName() + " in the schema, but " + type.getName() + " is not an enum", at,
                    definition);
            return;
        }
        if (!(type instanceof EnumElement enumElement) || !checkedEnums.add(enumType.getName() + "|" + type.getName())) {
            return;
        }
        Map<String, EnumValueDefinition> schemaValues = new LinkedHashMap<>();
        for (EnumValueDefinition value : enumValues(enumType.getName())) {
            schemaValues.put(value.getName(), value);
        }
        Set<String> javaValues = new LinkedHashSet<>();
        for (EnumConstantElement constant : enumElement.elements()) {
            String name = JavaTypes.graphQLName(constant, constant.getName());
            javaValues.add(name);
            EnumBinding bound = new EnumBinding(constant.getName(), type.getSimpleName() + "." + constant.getName());
            List<EnumBinding> bindings = enumConstants(enumType.getName()).computeIfAbsent(name, value -> new ArrayList<>());
            // every binding is checked, those of all the dependencies included, so that the
            // order of the classpath does not decide whether a conflict is found
            for (EnumBinding previous : bindings) {
                if (!previous.constant().equals(constant.getName())) {
                    // the runtime converts an enum value to a single constant name for every Java enum
                    fail("The value " + name + " of the enum " + enumType.getName() + " is bound to " + previous.boundBy()
                            + " and to " + bound.boundBy() + ". Java enums bound to the same schema enum must use the same constant"
                            + " name for each value, in this module and the modules it depends on", constant,
                            schemaValues.containsKey(name) ? schemaValues.get(name) : enumType);
                    break;
                }
            }
            if (bindings.stream().noneMatch(previous -> previous.constant().equals(constant.getName()))) {
                bindings.add(bound);
            }
            enumValues.add(enumType.getName() + "." + name + "=" + constant.getName());
            if (!schemaValues.containsKey(name)) {
                fail("The constant " + constant.getName() + " of " + type.getName() + " is not a value of the enum "
                        + enumType.getName(), constant, enumType);
            }
        }
        for (EnumValueDefinition value : schemaValues.values()) {
            if (!javaValues.contains(value.getName())) {
                fail("The enum " + enumType.getName() + " has the value " + value.getName() + ", which " + type.getName()
                        + " has no constant for", type, value);
            }
        }
    }

    /**
     * The constants that the values of a schema enum are bound to, starting with those of the
     * Java enums of the modules on the classpath.
     */
    private Map<String, List<EnumBinding>> enumConstants(String enumName) {
        return enumConstants.computeIfAbsent(enumName, name -> {
            Map<String, List<EnumBinding>> constants = new HashMap<>();
            String prefix = name + ".";
            for (String line : files.externalEnumValues()) {
                int equals = line.indexOf('=');
                if (line.startsWith(prefix) && equals > prefix.length()) {
                    String constant = line.substring(equals + 1);
                    List<EnumBinding> bindings = constants.computeIfAbsent(line.substring(prefix.length(), equals), value -> new ArrayList<>());
                    // each constant that a dependency binds the value to, not only the first found
                    if (bindings.stream().noneMatch(binding -> binding.constant().equals(constant))) {
                        bindings.add(new EnumBinding(constant, "the constant " + constant + " of a Java enum of a dependency"));
                    }
                }
            }
            return constants;
        });
    }

    private void checkScalar(String scalar, ClassElement type, Element at, Node<?> definition, String what) {
        if (!isScalarCompatible(scalar, type)) {
            fail(what + " has the type " + scalar + " in the schema, which " + type.getName() + " does not map to", at, definition);
        }
    }

    /**
     * @param scalar the name of a scalar of the schema
     * @param type   a Java type
     * @return whether values of the scalar map to the type: a custom scalar maps to any type
     */
    static boolean isScalarCompatible(String scalar, ClassElement type) {
        String name = type.getName();
        return switch (scalar) {
            case "Int" -> INTEGRAL.contains(name);
            case "Float" -> INTEGRAL.contains(name) || FLOATING.contains(name);
            case "Boolean" -> BOOLEAN.contains(name);
            case "String", "ID" -> !JavaTypes.isMap(type) && !BOOLEAN.contains(name);
            default -> true;
        };
    }

    private Map<String, FieldDefinition> fields(String typeName) {
        Map<String, FieldDefinition> fields = new LinkedHashMap<>();
        TypeDefinition<?> definition = registry.getTypeOrNull(typeName);
        if (definition instanceof ObjectTypeDefinition object) {
            object.getFieldDefinitions().forEach(field -> fields.put(field.getName(), field));
        } else if (definition instanceof InterfaceTypeDefinition object) {
            object.getFieldDefinitions().forEach(field -> fields.put(field.getName(), field));
        }
        registry.objectTypeExtensions().getOrDefault(typeName, List.of())
                .forEach(extension -> extension.getFieldDefinitions().forEach(field -> fields.put(field.getName(), field)));
        registry.interfaceTypeExtensions().getOrDefault(typeName, List.of())
                .forEach(extension -> extension.getFieldDefinitions().forEach(field -> fields.put(field.getName(), field)));
        return fields;
    }

    private Map<String, InputValueDefinition> inputFields(String typeName) {
        Map<String, InputValueDefinition> fields = new LinkedHashMap<>();
        java.util.Optional.ofNullable(registry.getTypeOrNull(typeName, InputObjectTypeDefinition.class))
                .ifPresent(definition -> definition.getInputValueDefinitions().forEach(field -> fields.put(field.getName(), field)));
        registry.inputObjectTypeExtensions().getOrDefault(typeName, List.of())
                .forEach(extension -> extension.getInputValueDefinitions().forEach(field -> fields.put(field.getName(), field)));
        return fields;
    }

    private List<EnumValueDefinition> enumValues(String typeName) {
        List<EnumValueDefinition> values = new ArrayList<>();
        java.util.Optional.ofNullable(registry.getTypeOrNull(typeName, EnumTypeDefinition.class)).ifPresent(definition -> values.addAll(definition.getEnumValueDefinitions()));
        registry.enumTypeExtensions().getOrDefault(typeName, List.of())
                .forEach(extension -> values.addAll(extension.getEnumValueDefinitions()));
        return values;
    }

    /**
     * The readable properties of a class by the names of their fields, as the default property
     * fetcher reads them: a property that {@code @GraphQLName} names for a field, even by its own
     * name, takes precedence over one whose Java name is the field's, in whichever order the class
     * declares them. Of two properties that {@code @GraphQLName} names for the same field, the
     * second is put in {@code ambiguous}: a field of the schema that reads it fails the compilation,
     * as which of them the fetcher reads would depend on their order.
     */
    private Map<String, PropertyElement> properties(ClassElement type, Map<String, PropertyElement> ambiguous) {
        Map<String, PropertyElement> properties = new HashMap<>();
        Map<String, PropertyElement> plain = new HashMap<>();
        for (PropertyElement property : JavaTypes.beanProperties(type)) {
            if (!JavaTypes.isIgnoredOutput(property) && !property.isWriteOnly()) {
                String name = JavaTypes.graphQLName(property, property.getName());
                boolean explicit = property.stringValue(GraphQLName.class).filter(value -> !value.isEmpty()).isPresent();
                if (!explicit) {
                    plain.putIfAbsent(name, property);
                    continue;
                }
                if (properties.putIfAbsent(name, property) != null) {
                    ambiguous.putIfAbsent(name, property);
                }
            }
        }
        plain.forEach(properties::putIfAbsent);
        return properties;
    }

    private static String boxed(String primitive) {
        return switch (primitive) {
            case "int" -> "Integer";
            case "char" -> "Character";
            default -> Character.toUpperCase(primitive.charAt(0)) + primitive.substring(1);
        };
    }

    private static String describe(MethodElement method) {
        return method.getOwningType().getSimpleName() + "." + method.getName();
    }

    /**
     * The Java constant a schema enum value is bound to.
     *
     * @param constant the name of the constant
     * @param boundBy  what binds it, for messages
     */
    private record EnumBinding(String constant, String boundBy) {
    }

    /**
     * An SDL definition of a module, for messages.
     *
     * @param fragment the SDL file that has it
     * @param node     the definition
     */
    private record Definition(SchemaFiles.Fragment fragment, Node<?> node) {
    }

    /**
     * A mismatch, and the element that causes it.
     *
     * @param message the message
     * @param element the element
     */
    private record Problem(String message, @Nullable Element element) {
    }

    /**
     * What the checks of the output types have recorded, to undo the check of a property that the
     * fetcher may not read.
     *
     * @param problems   how many problems were recorded
     * @param outputs    the output types that were checked
     * @param enums      the enum types that were checked
     * @param enumValues the enum values that were bound
     * @param constants  the constants that the values of each schema enum were bound to
     */
    private record Checked(int problems, Set<String> outputs, Set<String> enums, Set<String> enumValues,
                           Map<String, Map<String, List<EnumBinding>>> constants) {
        void restore(SchemaValidator validator) {
            validator.problems.subList(problems, validator.problems.size()).clear();
            validator.checkedOutputs.retainAll(outputs);
            validator.checkedEnums.retainAll(enums);
            validator.enumValues.retainAll(enumValues);
            validator.enumConstants.clear();
            validator.enumConstants.putAll(copy(constants));
        }
    }

    /**
     * The object types a class is bound to.
     *
     * @param resolved the object type that the runtime resolves a value of the class to from its
     *                 names, if any
     * @param generic  whether the class declares type parameters
     * @param types    the object types it is bound to
     */
    private record ObjectBinding(@Nullable String resolved, boolean generic, Set<String> types) {
    }
}
