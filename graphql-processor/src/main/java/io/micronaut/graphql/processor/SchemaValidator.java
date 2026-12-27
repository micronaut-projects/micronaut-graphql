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

import graphql.language.ArrayValue;
import graphql.language.AstPrinter;
import graphql.language.EnumTypeDefinition;
import graphql.language.FieldDefinition;
import graphql.language.FloatValue;
import graphql.language.InputObjectTypeDefinition;
import graphql.language.InputValueDefinition;
import graphql.language.IntValue;
import graphql.language.InterfaceTypeDefinition;
import graphql.language.ListType;
import graphql.language.NonNullType;
import graphql.language.NullValue;
import graphql.language.ObjectField;
import graphql.language.ObjectTypeDefinition;
import graphql.language.ObjectValue;
import graphql.language.OperationTypeDefinition;
import graphql.language.ScalarTypeDefinition;
import graphql.language.StringValue;
import graphql.language.Type;
import graphql.language.TypeDefinition;
import graphql.language.TypeName;
import graphql.language.UnionTypeDefinition;
import graphql.language.Value;
import graphql.parser.Parser;
import graphql.schema.idl.TypeDefinitionRegistry;
import graphql.schema.idl.TypeInfo;
import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.graphql.annotation.Argument;
import io.micronaut.graphql.annotation.ContextValue;
import io.micronaut.graphql.annotation.Source;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.ConstructorElement;
import io.micronaut.inject.ast.Element;
import io.micronaut.inject.ast.KotlinParameterElement;
import io.micronaut.inject.ast.MemberElement;
import io.micronaut.inject.ast.MethodElement;
import io.micronaut.inject.ast.ParameterElement;
import io.micronaut.inject.ast.PropertyElement;
import io.micronaut.inject.visitor.VisitorContext;
import org.jspecify.annotations.Nullable;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

/**
 * Checks resolver methods, and the Java types they return and take, against the schema.
 * Every mismatch fails the build, reported on the Java element that causes it, if any.
 *
 * @since 6.0.0
 */
final class SchemaValidator {

    static final Set<String> BUILT_IN_SCALARS = Set.of("String", "Int", "Float", "Boolean", "ID");

    /**
     * The results of the methods that return nothing.
     */
    private static final Set<String> NO_VALUE = Set.of("void", "java.lang.Void", "kotlin.Unit");
    /**
     * How the messages about a field start, followed by its coordinate.
     */
    private static final String THE_FIELD = "The field ";
    /**
     * Why the introspection of a class does not carry the annotations of a property, for messages.
     */
    private static final String WITHOUT_METADATA = "is generated without annotation metadata";
    private static final String WITHOUT_PROPERTY = "does not include the property";
    private static final String THE_ARGUMENT = " has the argument ";
    private static final String DATA_FETCHING_ENVIRONMENT = "graphql.schema.DataFetchingEnvironment";
    private static final String VALID = "jakarta.validation.Valid";
    /**
     * The kinds of operations, in the order in which the problems of their fields are reported.
     */
    private static final List<String> OPERATIONS = List.of("query", "mutation", "subscription");

    private final VisitorContext context;
    private final SchemaFiles files;
    private final List<ResolverBinding> bindings;
    private final TypeDefinitionRegistry registry;
    private final Problems problems;
    private final ScalarChecks scalars;
    private final Map<String, List<FieldDefinition>> addedFields;
    private final Map<String, String> rootTypes;
    /**
     * What the checks of the output types have recorded, replaced by a copy for a check that may be
     * undone, so it is always read from this field, as that of the input types is.
     */
    private Outputs outputs;
    private Inputs inputs = new Inputs(new CheckedUses(), new TreeSet<>(), new LinkedHashMap<>(), new HashSet<>());
    private final ScalarTypes scalarTypes;
    /**
     * The fields that the resolver methods of the module and of its dependencies resolve.
     */
    private final Set<String> resolvedFields = new HashSet<>();
    private final Map<String, Map<String, FieldDefinition>> fieldsByType = new HashMap<>();

    /**
     * @param context     the visitor context
     * @param files       the SDL files
     * @param bindings    the resolver methods of the compilation
     * @param registry    the types of the schema, which the SDL files define
     * @param addedFields the fields that the module adds to the object types of its dependencies, by
     *                    the name of the type
     * @param scalars     the scalars that annotations and build options map Java types to
     * @param problems    where the mismatches are recorded
     */
    SchemaValidator(VisitorContext context, SchemaFiles files, List<ResolverBinding> bindings, TypeDefinitionRegistry registry,
                    Map<String, List<FieldDefinition>> addedFields, ScalarTypes scalars, Problems problems) {
        this.context = context;
        this.files = files;
        this.bindings = bindings;
        this.registry = registry;
        this.scalarTypes = scalars;
        this.addedFields = addedFields;
        this.scalars = new ScalarChecks(scalars);
        this.problems = problems;
        this.rootTypes = rootTypes(registry);
        this.outputs = new Outputs(new CheckedUses(), new HashSet<>(), new HashSet<>(), new LinkedHashMap<>(), new HashSet<>(),
                new LinkedHashSet<>(), new EnumBindings(registry, files.externalEnumValues(), problems),
                new ObjectTypes(context, registry), new InputAccessCheck(context, problems));
    }

    void validate() {
        Set<String> external = externalCoordinates();
        resolvedFields.addAll(external);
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
                problems.fail("The schema has no " + binding.typeName() + " type for " + describe(binding.method())
                        + " to resolve a field of", binding.method());
                continue;
            }
            String coordinate = typeName + "." + binding.fieldName();
            ResolverBinding previous = bound.put(coordinate, binding);
            if (previous != null) {
                problems.fail(THE_FIELD + coordinate + " is already resolved by " + describe(previous.method()), binding.method(),
                        fields(typeName).get(binding.fieldName()));
                continue;
            }
            if (external.contains(coordinate)) {
                problems.fail(THE_FIELD + coordinate + " is already resolved by a resolver method of a dependency", binding.method(),
                        fields(typeName).get(binding.fieldName()));
                continue;
            }
            validate(binding);
        }
        checkRootFields();
        checkAddedFields();
        for (Warning warning : outputs.warnings()) {
            problems.warn(warning.message(), warning.element(), null);
        }
        outputs.inputAccess().report(!outputs.untypedTypes().isEmpty());
    }

    /**
     * @return the Kotlin classes of the input types that are built through a constructor with
     * parameters, whose constructors a native image must register: the runtime looks up the
     * synthetic constructor of a Kotlin class that applies default arguments. Other classes are
     * built through bean introspection alone
     */
    Set<String> constructedInputs() {
        return inputs.constructed();
    }

    /**
     * @param binding a resolver method of the module
     * @return the field that it resolves, as {@code Type.field}
     */
    String coordinate(ResolverBinding binding) {
        return binding.schemaTypeName(rootTypes) + "." + binding.fieldName();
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
        return outputs.enums().enumValues();
    }

    /**
     * @return the object type of each class that the schema's object types are bound to, by binary
     * class name
     * @see ObjectTypes#typeNames()
     */
    Map<String, String> typeNames() {
        return outputs.objectTypes().typeNames();
    }

    /**
     * @return the Java property that each field of an object type that no resolver method
     * resolves is read from, for each class it is read from, as {@code class#field=property}
     * lines
     */
    Set<String> fieldProperties() {
        return lines(outputs.fieldProperties(), outputs.ambiguousFields());
    }

    /**
     * @return the constructor parameter or writable property that each field of an input object
     * type sets, for each input type and class it builds, as {@code inputType|class#field=property}
     * lines
     */
    Set<String> inputProperties() {
        return lines(inputs.properties(), inputs.ambiguous());
    }

    private static Set<String> lines(Map<String, String> properties, Set<String> ambiguous) {
        Set<String> lines = new LinkedHashSet<>();
        properties.forEach((key, property) -> {
            if (!ambiguous.contains(key)) {
                lines.add(key + "=" + property);
            }
        });
        return lines;
    }

    private void setFrom(String inputTypeName, ClassElement type, String field, String property) {
        String key = inputTypeName + "|" + type.getName() + "#" + field;
        String previous = inputs.properties().putIfAbsent(key, property);
        if (previous != null && !previous.equals(property)) {
            inputs.ambiguous().add(key);
        }
    }

    private void readFrom(ClassElement type, String field, String property) {
        String key = type.getName() + "#" + field;
        String previous = outputs.fieldProperties().putIfAbsent(key, property);
        if (previous != null && !previous.equals(property)) {
            outputs.ambiguousFields().add(key);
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
            for (String operation : OPERATIONS) {
                String typeName = capitalized(operation);
                if (registry.getTypeOrNull(typeName) != null) {
                    roots.put(operation, typeName);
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
                problems.fail(THE_FIELD + coordinate + " is resolved by resolver methods of " + String.join(" and of ", modules)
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
            problems.fail(binding.kind() == ResolverBinding.Kind.FIELD
                    ? "The schema has no object type " + typeName + " for the @Source type " + binding.sourceType().getName()
                    + ". Name the type with @GraphQLName, or set @Field(type = ...)"
                    : "The schema has no " + binding.typeName() + " type for the field " + binding.fieldName(), method, type);
            return;
        }
        FieldDefinition field = fields(typeName).get(binding.fieldName());
        if (field == null) {
            problems.fail("The schema has no field " + coordinate + " for " + describe(method) + " to resolve", method, type);
            return;
        }
        Map<String, InputValueDefinition> arguments = new LinkedHashMap<>();
        for (InputValueDefinition argument : field.getInputValueDefinitions()) {
            arguments.put(argument.getName(), argument);
        }
        Map<String, InputValueDefinition> unbound = new LinkedHashMap<>(arguments);
        for (ResolverBinding.ArgumentBinding argument : binding.arguments()) {
            InputValueDefinition definition = arguments.get(argument.name());
            ParameterElement parameter = argument.parameter();
            unbound.remove(argument.name());
            if (definition == null) {
                problems.fail(THE_FIELD + coordinate + " has no argument " + argument.name()
                        + (arguments.isEmpty() ? "" : ". Its arguments are " + String.join(", ", arguments.keySet())), parameter, field);
                continue;
            }
            Usage usage = new Usage(parameter, definition, "The argument " + coordinate + "(" + argument.name() + ")");
            Type<?> bound = boundType(definition, parameter.getType());
            checkCascade(bound, parameter, parameter.getGenericType(), usage);
            checkInput(bound, DeclaredType.of(parameter.getGenericType()), usage);
        }
        checkUnbound(binding, coordinate, unbound);
        checkResult(binding, field, coordinate);
    }

    /**
     * Fails for the arguments that a client can give and the resolver method would not see.
     *
     * @param arguments the arguments of the field that no parameter of the method is bound to
     */
    private void checkUnbound(ResolverBinding binding, String coordinate, Map<String, InputValueDefinition> arguments) {
        MethodElement method = binding.method();
        for (ParameterElement parameter : method.getParameters()) {
            if (receivesEnvironment(parameter)) {
                return;
            }
        }
        for (InputValueDefinition argument : arguments.values()) {
            problems.fail(THE_FIELD + coordinate + THE_ARGUMENT + argument.getName() + (binding.batched()
                    ? ", which the @Batched method " + describe(method) + " cannot take. Resolve the field with a @Field method that is not @Batched"
                    : ", which no parameter of " + describe(method) + " takes. Add a parameter for it, or a DataFetchingEnvironment to read it from"),
                    method, argument);
        }
    }

    /**
     * @return whether the runtime gives the parameter the execution environment, which the method can read
     * any argument from. With one of these annotations, a parameter of that type gets another value
     */
    private static boolean receivesEnvironment(ParameterElement parameter) {
        return JavaTypes.isNamed(parameter.getGenericType(), DATA_FETCHING_ENVIRONMENT)
                && !parameter.hasAnnotation(Argument.class)
                && !parameter.hasAnnotation(Source.class)
                && !parameter.hasAnnotation(ContextValue.class);
    }

    private void checkResult(ResolverBinding binding, FieldDefinition field, String coordinate) {
        MethodElement method = binding.method();
        // the annotations of its @GraphQLApi class say nothing of its result
        MethodElement annotated = JavaTypes.withoutClassAnnotations(method);
        ClassElement type = method.isSuspend()
                ? JavaTypes.unwrapSuspendResult(method)
                : method.getGenericReturnType();
        // The Java signature of a suspend function returns a nullable Object, whatever the function returns
        boolean nullable = method.isSuspend() ? JavaTypes.isNullableSuspendResult(method, type) : JavaTypes.isNullable(annotated, type);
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
            type = JavaTypes.batchedValue(type);
            // the value of each parent, as in Map<Book, @Nullable Author> or List<@Nullable Author>
            nullable = nullable || JavaTypes.isNullableType(type);
        }
        Result result = Result.of(DeclaredType.of(type), nullable);
        if (NO_VALUE.contains(result.type().getName())) {
            problems.fail("The resolver of " + coordinate + " returns no value", method, field);
            return;
        }
        checkOutput(field.getType(), result, new Usage(annotated, field, THE_FIELD + coordinate));
    }

    private void checkRootFields() {
        for (Map.Entry<String, String> root : rootTypes.entrySet()) {
            String typeName = root.getValue();
            if (!(registry.getTypeOrNull(typeName) instanceof ObjectTypeDefinition)) {
                continue;
            }
            String annotation = "@" + capitalized(root.getKey());
            for (FieldDefinition field : fields(typeName).values()) {
                String fieldName = field.getName();
                if (!resolvedFields.contains(typeName + "." + fieldName)) {
                    // only the SDL has the field, so no Java element causes the error
                    problems.fail("No resolver method resolves the field " + typeName + "." + fieldName
                            + ". Add a " + annotation + " method named " + fieldName + " to a @GraphQLApi bean", null, field);
                }
            }
        }
    }

    /**
     * Fails for the fields that this module adds to the object types of its dependencies and that
     * nothing resolves. The resolver methods of a dependency return values of its own classes, which
     * the compilation of this module does not check, so a property resolves such a field only if a
     * class that this module returns for the type has it.
     */
    private void checkAddedFields() {
        addedFields.forEach((typeName, fields) -> {
            if (rootTypes.containsValue(typeName) || outputs.checkedTypes().contains(typeName) || outputs.untypedTypes().contains(typeName)) {
                return;
            }
            for (FieldDefinition field : fields) {
                if (!resolvedFields.contains(typeName + "." + field.getName())) {
                    problems.fail("No resolver method resolves the field " + typeName + "." + field.getName()
                            + ", which this module adds to a type of a dependency, and no resolver method of this module returns a class"
                            + " for the type, whose property could give the field. Add a @Field method named " + field.getName()
                            + " to a @GraphQLApi bean", null, field);
                }
            }
        });
    }

    /**
     * Records the types that a value of a class that is not known can be given for: the type of the
     * schema that it is used for, and those that its fields lead to.
     */
    private void addUntyped(String typeName) {
        TypeDefinition<?> type = registry.getTypeOrNull(typeName);
        boolean isAbstract = type instanceof InterfaceTypeDefinition || type instanceof UnionTypeDefinition;
        if (!isAbstract && !(type instanceof ObjectTypeDefinition) || !outputs.untypedTypes().add(typeName)) {
            return;
        }
        if (isAbstract) {
            outputs.objectTypes().possibleTypes(type).forEach(this::addUntyped);
        }
        for (FieldDefinition field : fields(typeName).values()) {
            if (!resolvedFields.contains(typeName + "." + field.getName())) {
                addUntyped(TypeInfo.typeInfo(field.getType()).getName());
            }
        }
    }

    /**
     * Checks the upper bound of a wildcard, such as that of the elements of a
     * {@code List<? extends Book>}. The values of a bound that is not final can fit where the bound
     * does not, such as those of a subclass that has the property of a field. A mismatch is then not
     * reported, and the wildcard is left unchecked.
     *
     * @param bound the bound, or {@code null} if nothing tells it
     * @param check checks the bound
     */
    private void checkBound(@Nullable ClassElement bound, Runnable check) {
        if (bound == null) {
            return;
        }
        if (isExact(bound)) {
            check.run();
            return;
        }
        int found = problems.size();
        Outputs outputsBefore = outputs;
        Inputs inputsBefore = inputs;
        outputs = outputs.copy();
        inputs = inputs.copy();
        check.run();
        if (problems.size() > found) {
            problems.truncate(found);
            outputs = outputsBefore;
            inputs = inputsBefore;
        }
    }

    /**
     * @return whether the values of a wildcard have no other class than its bound, and the wildcard is
     * declared so. Kotlin writes one for a {@code List<Book>} of an open class, and also of an enum
     * or a generic class, which can be final: a module that declares no wildcard gets no error for it
     */
    private static boolean isExact(ClassElement bound) {
        ClassElement type = JavaTypes.resolved(bound);
        return type.isFinal() && !type.isEnum() && type.getTypeArguments().isEmpty();
    }

    private void checkOutput(Type<?> schemaType, Result result, Usage usage) {
        ClassElement type = result.type();
        if (schemaType instanceof NonNullType nonNull) {
            if (result.nullable()) {
                problems.fail(usage, " is non-null in the schema, but " + type.getName() + " is declared nullable");
                return;
            }
            checkOutput(nonNull.getType(), result, usage);
            return;
        }
        if (JavaTypes.isUntyped(type)) {
            ClassElement bound = JavaTypes.upperBound(type);
            if (bound == null || !isExact(bound)) {
                // a class that is not known can have the properties that the bound does not
                addUntyped(TypeInfo.typeInfo(schemaType).getName());
            }
            checkBound(bound, () -> checkOutputType(schemaType, DeclaredType.of(bound, result.declared().field()), usage));
            return;
        }
        checkOutputType(schemaType, result.declared(), usage);
    }

    private void checkOutputType(Type<?> schemaType, DeclaredType type, Usage usage) {
        if (schemaType instanceof ListType list) {
            checkOutputList(list, type, usage);
            return;
        }
        checkOutputValue((TypeName) schemaType, type, usage);
    }

    private void checkOutputList(ListType list, DeclaredType declared, Usage usage) {
        ClassElement type = declared.type();
        if (!JavaTypes.isCollection(type) && !JavaTypes.isMulti(type)) {
            problems.fail(usage, " is a list in the schema, but " + type.getName() + " is not a collection");
            return;
        }
        DeclaredType element = declared.map(JavaTypes::elementType);
        checkOutput(list.getType(), Result.of(element, JavaTypes.isNullableType(element.nullability())), usage.element());
    }

    private void checkOutputValue(TypeName schemaType, DeclaredType declared, Usage usage) {
        ClassElement type = declared.type();
        TypeDefinition<?> typeDefinition = registry.getTypeOrNull(schemaType.getName());
        if (JavaTypes.isMulti(type)) {
            // a publisher of several values gives a field that is not a list only its first value,
            // even a custom scalar's, which a collection can fill
            problems.fail(usage, " is not a list in the schema, but " + type.getName() + " publishes several values");
            return;
        }
        if (!checkNoCollection(typeDefinition, type, usage)) {
            return;
        }
        if (typeDefinition instanceof ScalarTypeDefinition scalar) {
            checkScalar(scalar.getName(), declared.scalar(), usage);
        } else if (typeDefinition instanceof EnumTypeDefinition enumType) {
            outputs.enums().checkEnum(enumType, JavaTypes.resolved(type), usage);
        } else if (typeDefinition instanceof ObjectTypeDefinition object) {
            checkObject(object.getName(), type);
        } else if (typeDefinition instanceof UnionTypeDefinition || typeDefinition instanceof InterfaceTypeDefinition) {
            checkAbstract(typeDefinition, type, usage);
        }
    }

    /**
     * Fails for a collection that is used for a type of the schema that is not a list, unless it is
     * one value of a scalar: a custom scalar's coercer can read and build any collection, and a class
     * that is mapped to a scalar as a whole is one value of a built-in one too.
     *
     * @return whether the Java type can be used for the type of the schema
     */
    private boolean checkNoCollection(@Nullable TypeDefinition<?> typeDefinition, ClassElement type, Usage usage) {
        if (!JavaTypes.isCollection(type)
                || typeDefinition instanceof ScalarTypeDefinition scalar
                && (!BUILT_IN_SCALARS.contains(scalar.getName()) || scalarTypes.collectionScalar(type) != null)) {
            return true;
        }
        problems.fail(usage, " is not a list in the schema, but " + type.getName() + " is a collection");
        return false;
    }

    private void checkObject(String typeName, ClassElement type) {
        if (JavaTypes.isMap(type)) {
            addUntyped(typeName);
            return;
        }
        outputs.checkedTypes().add(typeName);
        if (!outputs.checked().add(typeName, type)) {
            return;
        }
        outputs.inputAccess().addOutputType(type);
        outputs.objectTypes().bind(typeName, type);
        ReadableProperties properties = new ReadableProperties(type, context);
        checkAccess(properties.introspection());
        for (FieldDefinition field : fields(typeName).values()) {
            String coordinate = typeName + "." + field.getName();
            if (resolvedFields.contains(coordinate)) {
                checkNotRestricted(field, coordinate, properties);
            } else {
                checkField(field, coordinate, properties);
            }
        }
    }

    /**
     * Fails for the access annotations of every property and component named for a field that a
     * {@code @Field} method resolves, not only of the one the fetcher would read: none of them is
     * read for it.
     */
    private void checkNotRestricted(FieldDefinition field, String coordinate, ReadableProperties properties) {
        for (ReadableProperties.Property named : properties.restricted(field.getName())) {
            problems.fail("The " + describe(named) + " has an access annotation,"
                    + " which has no effect, as a @Field method resolves the field " + coordinate + ". Annotate the"
                    + " method instead", named.element(), field);
        }
    }

    /**
     * Checks a field that no resolver method resolves, which the fetcher reads from the class.
     */
    private void checkField(FieldDefinition field, String coordinate, ReadableProperties properties) {
        ClassElement type = properties.type();
        ReadableProperties.Property named = properties.named(field.getName());
        if (named == null) {
            problems.fail("No resolver method or property resolves the field " + coordinate + ": " + type.getName()
                    + " has no property " + field.getName() + ", and no @Field method resolves it", type, field);
            return;
        }
        ReadableProperties.Property other = properties.ambiguous(field.getName());
        if (other != null) {
            problems.fail("The " + (named.isComponent() ? "components " : "properties ") + named.name() + " and " + other.name()
                    + " of " + type.getName() + " are both named " + field.getName() + " with @GraphQLName, so which of them the field "
                    + coordinate + " reads would depend on their order: name only one of them for the field", other.element(), field);
            return;
        }
        ReadableProperties.Property read = readable(field, coordinate, named, properties);
        if (read == null) {
            return;
        }
        checkNoArguments(field, coordinate, read);
        if (AccessAnnotations.isMissingOnAccessor(read, context)) {
            problems.fail(AccessAnnotations.missingOnAccessor(read, coordinate), read.element(), field);
        } else if (read.hasAccessAnnotation()) {
            checkAccess(read, field, properties.introspection());
        }
        if (properties.introspection().present() || read.name().equals(named.name())) {
            checkValue(field, coordinate, read);
        } else {
            // an introspection that another class declares reads what @GraphQLName names for the
            // field, in place of the property or component of the field's name in Java
            read = checkEither(field, coordinate, read, named);
        }
        // a component, by the name that the introspection of the record gives its accessor in Java
        readFrom(type, field.getName(), read.name());
        outputs.inputAccess().addOutputProperty(type, read.name());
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
     * @param named what is named for the field
     * @return what the field is read from, or {@code null} if the build failed
     */
    private ReadableProperties.@Nullable Property readable(FieldDefinition field, String coordinate, ReadableProperties.Property named,
                                                           ReadableProperties properties) {
        ClassElement type = properties.type();
        Introspection introspection = properties.introspection();
        if (named.name().equals(field.getName()) || introspection.reads(named.name(), field.getName())) {
            return named;
        }
        String reads = THE_FIELD + coordinate + " reads the property " + named.name() + " of " + type.getName()
                + ", which @GraphQLName names " + field.getName() + ", but a property is read by that name only through"
                + " bean introspection, and ";
        PropertyElement byName = properties.javaProperty(field.getName());
        String renamed = byName != null && introspection.present() ? introspection.introspectedName(byName) : null;
        if (renamed != null && !renamed.equals(field.getName())) {
            // the introspection reads it by its other name, and blocks its name in Java
            problems.fail(reads + "the introspection of " + type.getName() + " names the property " + field.getName()
                    + " of that name in Java " + renamed + ", so the field is always null", named.element(), field);
            return null;
        }
        // a precompiled generic record seen from Groovy has no bean properties, only its accessors
        MemberElement javaNamed = byName != null ? byName : properties.recordAccessor(field.getName());
        if (javaNamed != null) {
            return new ReadableProperties.Property(type, javaNamed);
        }
        if (introspection.present()) {
            problems.fail(reads + "the introspection of " + type.getName() + " "
                    + (introspection.metadata() ? WITHOUT_PROPERTY : WITHOUT_METADATA), named.element(), field);
            return null;
        }
        outputs.warnings().add(new Warning(reads + type.getName() + " is not annotated with @Introspected or @Serdeable: unless another"
                + " class introspects it, with @Introspected(classes = ...), the field is always null", named.element()));
        return named;
    }

    /**
     * Checks a field that the fetcher reads as the property of its name in Java, unless an
     * introspection that another class declares reads the property that {@code @GraphQLName}
     * names for it: the field is wrong only if neither fits it.
     *
     * @return the one that such an introspection is to read the field from: the property of the
     * field's name, unless only the other fits
     */
    private ReadableProperties.Property checkEither(FieldDefinition field, String coordinate, ReadableProperties.Property byName,
                                                    ReadableProperties.Property named) {
        Outputs before = outputs;
        boolean byNameFits = fits(field, coordinate, byName);
        Outputs withByName = outputs;
        outputs = before;
        boolean namedFits = fits(field, coordinate, named);
        if (byNameFits) {
            // the named element, which an introspection that another class declares reads, may
            // bind enum values that the runtime needs too. Whether it fits is checked on its own,
            // so that a conflict with the bindings of the element of the field's name is not taken
            // for a misfit: an element that fits is checked again with those bindings, as the
            // runtime may read either, and a value that the two bind to different constants is an error
            outputs = withByName;
            if (namedFits) {
                checkValue(field, coordinate, named);
            }
        } else if (namedFits) {
            String type = named.owner().getName();
            outputs.warnings().add(new Warning(THE_FIELD + coordinate + " is read as the " + describe(named)
                    + ", which @GraphQLName names " + field.getName() + ", only if another class introspects " + type
                    + " with @Introspected(classes = ...): otherwise the " + byName.kind() + " " + byName.name()
                    + " is read, which does not fit the field", byName.element()));
            return named;
        } else {
            // neither fits: the error is that of the element read without an introspection
            outputs = before;
            checkValue(field, coordinate, byName);
        }
        return byName;
    }

    /**
     * Checks on its own whether an element that the fetcher may read fits a field. What the check
     * records goes to a copy, so that a caller that does not keep it puts back the
     * {@link #outputs} from before, and its problems are forgotten.
     */
    private boolean fits(FieldDefinition field, String coordinate, ReadableProperties.Property read) {
        int found = problems.size();
        outputs = outputs.copy();
        checkValue(field, coordinate, read);
        boolean fits = problems.size() == found;
        problems.truncate(found);
        return fits;
    }

    /**
     * Fails for the arguments of a field that is read from a property.
     */
    private void checkNoArguments(FieldDefinition field, String coordinate, ReadableProperties.Property read) {
        for (InputValueDefinition argument : field.getInputValueDefinitions()) {
            problems.fail(THE_FIELD + coordinate + THE_ARGUMENT + argument.getName() + ", but is read from the " + describe(read)
                    + ", which takes no argument. Resolve the field with a @Field method that has a parameter for it", read.element(), argument);
        }
    }

    private void checkValue(FieldDefinition field, String coordinate, ReadableProperties.Property read) {
        AnnotationMetadata meta = SchemaGenerator.directionalMetadata(read.element(), true);
        DeclaredType type = SchemaGenerator.directionalType(read.element(), read.type(), true);
        checkOutput(field.getType(), Result.of(type, JavaTypes.isNullable(meta, type.nullability())),
                new Usage(read.element(), field, THE_FIELD + coordinate));
    }

    /**
     * Fails when the access annotation of a type would not be checked as it is declared.
     */
    private void checkAccess(Introspection introspection) {
        ClassElement type = introspection.type();
        if (!JavaTypes.hasAccessAnnotation(type)) {
            return;
        }
        if (!introspection.present()) {
            problems.fail(accessNotChecked(type.getName(), type), type);
        } else if (!introspection.metadata()) {
            problems.fail(accessNotCarried(type.getName(), type, WITHOUT_METADATA), type);
        } else {
            String problem = AccessAnnotations.problem(type.getName(), type);
            if (problem != null) {
                problems.fail(problem, type);
            }
        }
    }

    /**
     * Fails when the access annotation of a property or a record component would not be checked
     * as it is declared: the default property fetcher checks it only through bean introspection,
     * whose metadata must carry it.
     */
    private void checkAccess(ReadableProperties.Property read, FieldDefinition field, Introspection introspection) {
        String what = "The " + describe(read);
        if (!introspection.present()) {
            problems.fail(accessNotChecked(what, read.owner()), read.element(), field);
        } else if (!introspection.metadata()) {
            problems.fail(accessNotCarried(what, read.owner(), WITHOUT_METADATA), read.element(), field);
        } else if (!introspection.includes(read.name())) {
            problems.fail(accessNotCarried(what, read.owner(), WITHOUT_PROPERTY), read.element(), field);
        } else {
            String problem = AccessAnnotations.problem(what, AccessAnnotations.deciding(read));
            if (problem != null) {
                problems.fail(problem, read.element(), field);
            }
        }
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
     * type of the field's type, and resolves the fields of that object type.
     */
    private void checkAbstract(TypeDefinition<?> abstractType, ClassElement type, Usage usage) {
        String typeName = abstractType.getName();
        if (JavaTypes.isMap(type)) {
            addUntyped(typeName);
            return;
        }
        if (!outputs.checked().add(typeName, type)) {
            return;
        }
        Set<String> possibleTypes = outputs.objectTypes().possibleTypes(abstractType);
        Set<String> unmapped = new TreeSet<>(possibleTypes);
        boolean valid = true;
        for (ClassElement implementation : outputs.objectTypes().implementations(type, possibleTypes)) {
            String objectType = checkImplementation(abstractType, implementation, possibleTypes, usage);
            valid &= objectType != null;
            if (objectType != null) {
                unmapped.remove(objectType);
                checkObject(objectType, implementation);
            }
        }
        if (!ObjectTypes.isClosed(type)) {
            unmapped.forEach(this::addUntyped);
        } else if (valid && !unmapped.isEmpty() && JavaTypes.graphQLName(type).equals(typeName)) {
            // a sealed type with another name can stand for some of the values of the field's type
            problems.fail(usage, ofAbstract(abstractType) + ", but no permitted subtype of " + type.getName() + " maps to "
                    + String.join(" or ", unmapped) + ", which its values can be. Permit a class for each, or remove it from the "
                    + kind(abstractType));
        }
    }

    /**
     * @return the object type that a Java type maps to, or {@code null} if it is not a possible type
     * of the interface or union, which is recorded
     */
    private @Nullable String checkImplementation(TypeDefinition<?> abstractType, ClassElement implementation, Set<String> possibleTypes,
                                                 Usage usage) {
        String objectType = outputs.objectTypes().objectType(implementation);
        if (objectType != null && possibleTypes.contains(objectType)) {
            return objectType;
        }
        String mapping = ofAbstract(abstractType) + ", but " + implementation.getName() + ", which its values can be, maps to ";
        if (objectType == null) {
            problems.fail(usage, mapping + "no object type of the schema, so GraphQL cannot tell the type of"
                    + " such a value. Name it after one of " + String.join(", ", new TreeSet<>(possibleTypes))
                    + ", or with @GraphQLName");
        } else {
            problems.fail(usage, mapping + "the type " + objectType + ", which "
                    + (abstractType instanceof UnionTypeDefinition ? "is not a member of the union " : "does not implement the interface ")
                    + abstractType.getName());
        }
        return null;
    }

    private static String ofAbstract(TypeDefinition<?> abstractType) {
        return " has the " + kind(abstractType) + " type " + abstractType.getName();
    }

    private static String kind(TypeDefinition<?> abstractType) {
        return abstractType instanceof UnionTypeDefinition ? "union" : "interface";
    }

    private void checkInput(Type<?> schemaType, DeclaredType declared, Usage usage) {
        ClassElement type = declared.type();
        DeclaredType value = declared.map(JavaTypes::unwrapInput);
        if (schemaType instanceof NonNullType nonNull) {
            checkInputValue(nonNull.getType(), value, usage);
            return;
        }
        if (type.isPrimitive() && !type.isArray()) {
            problems.fail(usage, " is nullable in the schema, but bound to the primitive type " + type.getName()
                    + ". Use " + boxed(type.getName()) + ", or make the argument non-null");
            return;
        }
        if (value.type() == type && JavaTypes.excludesNull(SchemaGenerator.directionalMetadata(usage.at(), false),
                usage.at(), declared.nullability(), usage.nested())
                && !hasDefault(usage)) {
            problems.fail(usage, " is nullable in the schema, but bound to a " + type.getName() + " that cannot be null. Make it nullable,"
                    + " or make the schema type non-null" + (usage.nested() ? "" : " or give it a default value"));
            return;
        }
        checkInputValue(schemaType, value, usage);
    }

    /**
     * The type of the values that the runtime binds to an argument or an input field: a non-null
     * one for a primitive that has a default value, which is bound for an explicit null too. A
     * default of null is no value for a primitive, which an omitted argument would leave null.
     *
     * @param definition the argument or input field
     * @param type       the Java type it is bound to
     */
    private static Type<?> boundType(InputValueDefinition definition, ClassElement type) {
        Type<?> schemaType = definition.getType();
        if (hasValue(definition.getDefaultValue()) && !(schemaType instanceof NonNullType) && type.isPrimitive() && !type.isArray()) {
            return NonNullType.newNonNullType(schemaType).build();
        }
        return schemaType;
    }

    private static boolean hasValue(@Nullable Value<?> defaultValue) {
        return defaultValue != null && !(defaultValue instanceof NullValue);
    }

    /**
     * Fails for a {@code @Valid} on an {@code InputValue}, unless its type argument has one too: Bean
     * Validation then validates the {@code InputValue}, which has no constraints, and not the input
     * object in it, so the constraints of the input object are silently not checked.
     *
     * @param at   the argument, or what is validated of the input field, which has the {@code @Valid}
     * @param type its type
     */
    private void checkCascade(Type<?> schemaType, Element at, ClassElement type, Usage usage) {
        if (registry.getTypeOrNull(TypeInfo.typeInfo(schemaType).getName()) instanceof InputObjectTypeDefinition) {
            checkCascade(schemaType, type, hasValid(at.getAnnotationMetadata()), usage);
        }
    }

    private void checkCascade(Type<?> schemaType, ClassElement type, boolean valid, Usage usage) {
        if (JavaTypes.isNamed(type, JavaTypes.INPUT_VALUE) && (valid || hasValid(type.getTypeAnnotationMetadata()))
                && !isValidated(schemaType, JavaTypes.elementType(type))) {
            problems.fail(usage, " is an InputValue with @Valid, which does not validate the input object in it. "
                    + (isKapt(usage.at())
                    ? "Compile with KSP and annotate its type argument instead, as in InputValue<@Valid Input>, which kapt does not keep"
                    : "Annotate its type argument instead, as in InputValue<@Valid Input>"));
            return;
        }
        ClassElement value = JavaTypes.unwrapInput(type);
        if (nullable(schemaType) instanceof ListType list && JavaTypes.isCollection(value)) {
            checkCascade(list.getType(), JavaTypes.elementType(value), false, usage.element());
        }
    }

    /**
     * @return whether a type has a {@code @Valid}, or what it wraps, or its elements
     */
    private static boolean isValidated(Type<?> schemaType, ClassElement type) {
        if (hasValid(type.getTypeAnnotationMetadata())) {
            return true;
        }
        ClassElement value = JavaTypes.unwrapInput(type);
        if (value != type) {
            return isValidated(schemaType, value);
        }
        return nullable(schemaType) instanceof ListType list && JavaTypes.isCollection(type)
                && isValidated(list.getType(), JavaTypes.elementType(type));
    }

    private static Type<?> nullable(Type<?> type) {
        return type instanceof NonNullType nonNull ? nonNull.getType() : type;
    }

    private static boolean hasValid(AnnotationMetadata annotationMetadata) {
        return annotationMetadata.hasAnnotation(VALID);
    }

    /**
     * @param properties the properties of the class of an input object, by name
     * @param target     what sets an input field
     * @return what is validated of the input field: the properties of an input object are, so for a
     * constructor parameter the property of its name, with the type that the property has, unless
     * only the parameter has a {@code @Valid}
     */
    private static InputTarget validated(Type<?> schemaType, Map<String, PropertyElement> properties, InputTarget target) {
        if (target.element() instanceof ParameterElement parameter) {
            PropertyElement property = properties.get(parameter.getName());
            if (property != null) {
                ClassElement propertyType = property.getGenericType();
                return hasValid(property.getAnnotationMetadata()) || isValidated(schemaType, propertyType)
                        ? new InputTarget(property, propertyType) : target;
            }
        }
        return target;
    }

    /**
     * @return the properties of a class by name, in the order of the class, with the types that its
     * type arguments give them: those of a {@code Box<String>} are not those of a {@code Box<Integer>}
     */
    private static Map<String, PropertyElement> propertiesByJavaName(ClassElement type) {
        List<PropertyElement> properties = type.getBeanProperties();
        Map<String, PropertyElement> index = LinkedHashMap.newLinkedHashMap(properties.size());
        for (PropertyElement property : properties) {
            index.putIfAbsent(property.getName(), property);
        }
        return index;
    }

    /**
     * @return whether the element is compiled by kapt, whose stubs lack the annotations of type
     * arguments
     */
    private boolean isKapt(Element at) {
        MemberElement member = at instanceof ParameterElement parameter ? parameter.getMethodElement()
                : at instanceof MemberElement own ? own : null;
        return member != null && context.getLanguage() == VisitorContext.Language.JAVA && isKotlin(member.getDeclaringType());
    }

    /**
     * @return whether an argument or input field that a client omits has a value that is not null:
     * that of the schema, or that of a Kotlin constructor, which the runtime calls with its default
     * arguments, unlike a resolver method. A Kotlin type that is not nullable has that value for an
     * explicit null too
     */
    private boolean hasDefault(Usage usage) {
        if (usage.nested()) {
            return false;
        }
        if (usage.definition() instanceof InputValueDefinition definition && definition.getDefaultValue() != null) {
            return hasValue(definition.getDefaultValue());
        }
        if (!(usage.at() instanceof ParameterElement parameter) || !(parameter.getMethodElement() instanceof ConstructorElement constructor)) {
            return false;
        }
        // only KSP tells which parameters have a default argument
        return parameter instanceof KotlinParameterElement kotlin ? kotlin.hasDefault() : isKotlin(constructor.getDeclaringType());
    }

    private void checkInputValue(Type<?> schemaType, DeclaredType value, Usage usage) {
        if (JavaTypes.isUntyped(value.type())) {
            ClassElement bound = JavaTypes.upperBound(value.type());
            checkBound(bound, () -> checkInputType(schemaType, DeclaredType.of(bound, value.field()), usage));
            return;
        }
        checkInputType(schemaType, value, usage);
    }

    private void checkInputType(Type<?> schemaType, DeclaredType value, Usage usage) {
        ClassElement javaType = value.type();
        if (schemaType instanceof ListType list) {
            if (!JavaTypes.isCollection(javaType)) {
                problems.fail(usage, " is a list in the schema, but " + javaType.getName() + " is not a collection");
                return;
            }
            checkInput(list.getType(), value.map(JavaTypes::elementType), usage.element());
            return;
        }
        TypeDefinition<?> typeDefinition = registry.getTypeOrNull(((TypeName) schemaType).getName());
        if (!checkNoCollection(typeDefinition, javaType, usage)) {
            return;
        }
        if (typeDefinition instanceof ScalarTypeDefinition scalar) {
            checkScalar(scalar.getName(), value.scalar(), usage);
        } else if (typeDefinition instanceof EnumTypeDefinition enumType) {
            outputs.enums().checkEnum(enumType, JavaTypes.resolved(javaType), usage);
        } else if (typeDefinition instanceof InputObjectTypeDefinition input) {
            checkInputObject(input.getName(), javaType, usage);
        }
    }

    private void checkInputObject(String typeName, ClassElement type, Usage usage) {
        if (JavaTypes.isMap(type) || !inputs.checked().add(typeName, type)) {
            return;
        }
        if (!type.hasStereotype(JavaTypes.INTROSPECTED)) {
            problems.fail(usage, " has the input type " + typeName + ", which is built through bean introspection, but "
                    + type.getName() + " is not annotated with @Introspected or @Serdeable");
            return;
        }
        String nameless = ParameterNames.problem(type, context);
        if (nameless != null) {
            problems.fail(nameless, usage.at());
            return;
        }
        outputs.inputAccess().addInputType(typeName, type);
        Map<String, InputValueDefinition> fields = inputFields(typeName);
        Map<String, PropertyElement> properties = propertiesByJavaName(type);
        Map<String, InputTarget> targets = inputTargets(typeName, type, properties, fields.keySet());
        for (InputValueDefinition field : fields.values()) {
            InputTarget target = targets.get(field.getName());
            if (target == null) {
                problems.fail("The input type " + typeName + " has the field " + field.getName() + ", but " + type.getName()
                        + " has no constructor parameter or writable property named " + field.getName(), type, field);
                continue;
            }
            setFrom(typeName, type, field.getName(), target.element().getName());
            outputs.inputAccess().addInputField(typeName, type, target.element(), field);
            String coordinate = typeName + "." + field.getName();
            Usage fieldUsage = new Usage(target.element(), field, "The input field " + coordinate);
            checkDefaultValue(field, target, coordinate, fieldUsage);
            Type<?> bound = boundType(field, target.type());
            InputTarget validated = validated(bound, properties, target);
            checkCascade(bound, validated.element(), validated.type(), fieldUsage);
            checkInput(bound, SchemaGenerator.directionalType(target.element(), target.type(), false), fieldUsage);
        }
    }

    /**
     * Finds what the runtime sets when it builds an input object, and fails for a constructor
     * parameter that it has no value for.
     *
     * @param typeName   the input type
     * @param type       the class that is built for it
     * @param properties the properties of the class, by name
     * @param fields     the names of the fields of the input type
     * @return the constructor parameters of the class, and the writable properties that they do
     * not set, by the name of the input field that sets each
     */
    private Map<String, InputTarget> inputTargets(String typeName, ClassElement type,
                                                  Map<String, PropertyElement> properties, Set<String> fields) {
        Map<String, InputTarget> targets = new HashMap<>();
        Set<String> parameters = new HashSet<>();
        for (ParameterElement parameter : constructorParameters(type)) {
            // the runtime does not set a property that a parameter has the name of, an ignored one included
            parameters.add(parameter.getName());
            PropertyElement property = properties.get(parameter.getName());
            if (JavaTypes.isIgnoredInput(parameter)
                    || property != null && JavaTypes.isIgnored(type, parameter.getName())) {
                checkIgnoredParameter(parameter, type, typeName);
                continue;
            }
            String name = JavaTypes.inputName(type, parameter);
            targets.put(name, new InputTarget(parameter, parameter.getGenericType()));
            if (!fields.contains(name)) {
                problems.fail("The constructor parameter " + parameter.getName() + " of " + type.getName()
                        + " has no field in the input type " + typeName, parameter, registry.getTypeOrNull(typeName));
            }
        }
        for (PropertyElement property : properties.values()) {
            String name = JavaTypes.inputName(property, property.getName());
            // the runtime never sets an ignored property, nor one that a constructor parameter of the
            // same Java name sets, so an input field cannot bind to it
            if (!property.isReadOnly() && !parameters.contains(property.getName()) && !targets.containsKey(name)
                    && !JavaTypes.isIgnoredInput(property)) {
                targets.put(name, new InputTarget(property, property.getGenericType()));
            }
        }
        return targets;
    }

    /**
     * @return the parameters of the constructor that builds an input object, which is recorded
     * for the native image of a Kotlin class
     */
    private ParameterElement[] constructorParameters(ClassElement type) {
        ParameterElement[] parameters = type.getPrimaryConstructor()
                .map(MethodElement::getParameters)
                .orElse(ParameterElement.ZERO_PARAMETER_ELEMENTS);
        if (parameters.length > 0 && isKotlin(type)) {
            inputs.constructed().add(type.getName());
        }
        return parameters;
    }

    /**
     * Fails for an ignored constructor parameter that cannot be omitted safely. It is not an input
     * field: the runtime passes {@code InputValue.omitted()}, an empty {@code Optional}, the default
     * argument of a Kotlin parameter, or else {@code null}.
     */
    private void checkIgnoredParameter(ParameterElement parameter, ClassElement type, String typeName) {
        ClassElement paramType = parameter.getType();
        boolean wrapper = JavaTypes.isNamed(paramType, JavaTypes.INPUT_VALUE)
                || JavaTypes.isNamed(paramType, JavaTypes.OPTIONAL)
                || JavaTypes.isNamed(paramType, JavaTypes.OPTIONAL_INT)
                || JavaTypes.isNamed(paramType, JavaTypes.OPTIONAL_LONG)
                || JavaTypes.isNamed(paramType, JavaTypes.OPTIONAL_DOUBLE);
        // only KSP tells which parameters have a default argument
        boolean kotlinDefault = parameter instanceof KotlinParameterElement kotlin && kotlin.hasDefault();
        if (wrapper || kotlinDefault) {
            return;
        }
        if (paramType.isPrimitive() || JavaTypes.isNonNull(parameter, parameter.getGenericType())) {
            problems.fail("The constructor parameter " + parameter.getName() + " of " + type.getName() + " is ignored"
                    + " with @GraphQLIgnore, but the input type cannot be built without it. Make it nullable, or do"
                    + " not ignore it" + (isKapt(parameter) ? ". A default argument is only seen with KSP, as kapt does not"
                    + " tell of it: with kapt, declare the property in the body of the class instead" : ""),
                    parameter, registry.getTypeOrNull(typeName));
        }
    }

    /**
     * Checks the default value that {@code @Bindable(defaultValue = ...)}, or the
     * {@code @DefaultValue} of MicroProfile GraphQL, gives an input field against the default
     * value of the schema, which a schema file gives, as a generated schema does.
     */
    private void checkDefaultValue(InputValueDefinition field, InputTarget target, String coordinate, Usage usage) {
        Element element = target.element();
        String declared = JavaTypes.inputDefaultValue(element);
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
            String bindable = BindableDefaults.of(element);
            if (bindable == null) {
                return;
            }
            annotation = BindableDefaults.annotation(element);
            try {
                expected = BindableDefaults.toGraphQLValue(bindable, element, target.type(), field.getType(), scalarTypes);
            } catch (IllegalArgumentException e) {
                problems.fail(BindableDefaults.invalid(bindable, element, coordinate, field.getType(), e), element, field);
                return;
            }
        }
        Value<?> actual = field.getDefaultValue();
        if (actual == null) {
            problems.fail(usage, " has no default value in the schema, but the " + annotation + " of " + element.getName() + " gives it "
                    + AstPrinter.printAst(expected) + ". Give the field this default value in the schema file");
        } else if (!isSameDefault(expected, actual, TypeInfo.typeInfo(field.getType()).getName(), target.type())) {
            problems.fail(usage, " has the default value " + AstPrinter.printAst(actual) + " in the schema, but the " + annotation + " of "
                    + element.getName() + " gives it " + AstPrinter.printAst(expected));
        }
    }

    /**
     * @return whether two constant GraphQL values are the same: the fields of an object in any
     * order, and a number whatever its notation
     */
    private static boolean sameValue(Value<?> left, Value<?> right) {
        if (left instanceof ObjectValue leftObject && right instanceof ObjectValue rightObject) {
            return sameFields(leftObject.getObjectFields(), rightObject.getObjectFields());
        }
        if (left instanceof ArrayValue leftArray && right instanceof ArrayValue rightArray) {
            return sameValues(leftArray.getValues(), rightArray.getValues());
        }
        BigDecimal leftNumber = number(left);
        BigDecimal rightNumber = number(right);
        if (leftNumber != null && rightNumber != null) {
            return leftNumber.compareTo(rightNumber) == 0;
        }
        return AstPrinter.printAst(left).equals(AstPrinter.printAst(right));
    }

    /**
     * @return whether the default value of a schema file is the one that an annotation gives, and one that the scalar reads
     */
    private static boolean isSameDefault(Value<?> expected, Value<?> actual, String scalar, ClassElement type) {
        if (sameLongNumber(expected, actual, scalar)) {
            return BindableDefaults.isRead(actual, scalar, type);
        }
        return sameValue(expected, actual) && (number(actual) == null || BindableDefaults.isRead(actual, scalar, type));
    }

    /**
     * @return whether a default value of {@code @Bindable} is a number that is a string because it is too
     * long for a literal, and the schema file has the same number, such as {@code 1E+400}
     */
    private static boolean sameLongNumber(Value<?> expected, Value<?> actual, String scalar) {
        if (!(expected instanceof StringValue text) || text.getValue().length() <= BindableDefaults.MAX_LITERAL
                || scalar.equals(ScalarTypes.STRING) || scalar.equals(ScalarTypes.ID)) {
            return false;
        }
        try {
            BigDecimal number = actual instanceof StringValue other ? new BigDecimal(other.getValue()) : number(actual);
            return number != null && number.compareTo(new BigDecimal(text.getValue())) == 0;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    private static boolean sameFields(List<ObjectField> left, List<ObjectField> right) {
        Map<String, Value<?>> fields = new HashMap<>();
        for (ObjectField field : right) {
            fields.put(field.getName(), field.getValue());
        }
        if (fields.size() != left.size()) {
            return false;
        }
        for (ObjectField field : left) {
            Value<?> other = fields.get(field.getName());
            if (other == null || !sameValue(field.getValue(), other)) {
                return false;
            }
        }
        return true;
    }

    private static boolean sameValues(List<Value> left, List<Value> right) {
        if (left.size() != right.size()) {
            return false;
        }
        for (int i = 0; i < left.size(); i++) {
            if (!sameValue(left.get(i), right.get(i))) {
                return false;
            }
        }
        return true;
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

    private void checkScalar(String scalar, ClassElement type, Usage usage) {
        if (scalar.equals(ScalarTypes.UPLOAD)) {
            checkUpload(type, usage);
            return;
        }
        if (!scalars.accepts(scalar, type, usage.at())) {
            boolean text = scalar.equals(ScalarTypes.STRING) || scalar.equals(ScalarTypes.ID);
            problems.fail(usage, " has the type " + scalar + " in the schema, which " + type.getName() + " does not map to"
                    + (text && ScalarTypes.scalarName(type) == null
                    ? ". Use a String, or map the class to the scalar with @GraphQLScalar(\"" + scalar + "\")" : ""));
        }
    }

    /**
     * Fails for a use of the {@code Upload} scalar that the one the module provides does not
     * support, which is only an argument or an input field that takes the file, unless the
     * application maps the type to a scalar of its own with that name.
     */
    private void checkUpload(ClassElement type, Usage usage) {
        if (scalarTypes.maps(ScalarTypes.UPLOAD, usage.at(), type)) {
            return;
        }
        String upload = " has the type Upload in the schema, a file of a multipart request, which ";
        String mapping = "map the type to a scalar of the application with @GraphQLScalar(\"Upload\")";
        if (usage.definition() instanceof FieldDefinition) {
            problems.fail(usage, upload + "a field cannot return. Return another type, or " + mapping);
        } else if (type.isArray() || !ScalarTypes.UPLOAD.equals(ScalarTypes.scalarName(type))) {
            problems.fail(usage, upload + JavaTypes.describe(type) + " does not map to. Use " + ScalarTypes.FILE_UPLOAD + ", or " + mapping);
        }
    }

    /**
     * @return the fields of an object or interface type, those of its extensions included, by name.
     * They are collected once, as they are read for each resolver method and each class checked
     */
    private Map<String, FieldDefinition> fields(String typeName) {
        return fieldsByType.computeIfAbsent(typeName, this::collectFields);
    }

    private Map<String, FieldDefinition> collectFields(String typeName) {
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
        Optional.ofNullable(registry.getTypeOrNull(typeName, InputObjectTypeDefinition.class))
                .ifPresent(definition -> definition.getInputValueDefinitions().forEach(field -> fields.put(field.getName(), field)));
        registry.inputObjectTypeExtensions().getOrDefault(typeName, List.of())
                .forEach(extension -> extension.getInputValueDefinitions().forEach(field -> fields.put(field.getName(), field)));
        return fields;
    }

    private static String boxed(String primitive) {
        return switch (primitive) {
            case "int" -> "Integer";
            case "char" -> "Character";
            default -> capitalized(primitive);
        };
    }

    private static String capitalized(String name) {
        return Character.toUpperCase(name.charAt(0)) + name.substring(1);
    }

    private static String describe(MethodElement method) {
        return method.getOwningType().getSimpleName() + "." + method.getName();
    }

    private static String describe(ReadableProperties.Property property) {
        return property.kind() + " " + property.name() + " of " + property.owner().getName();
    }

    /**
     * The type of the value that a resolver, a property or a list gives, inside what wraps it.
     *
     * @param declared the type
     * @param nullable whether the value can be null
     */
    private record Result(DeclaredType declared, boolean nullable) {

        /**
         * @param declared the type, which can be a {@code DataFetcherResult}, an {@code Optional},
         *                 or an {@code Optional} in a {@code DataFetcherResult}
         * @param nullable whether it is declared nullable
         * @return the type inside, which is nullable too if a wrapper that can be empty wraps it
         */
        static Result of(DeclaredType declared, boolean nullable) {
            DeclaredType type = declared;
            boolean canBeNull = nullable;
            if (JavaTypes.isNamed(type.type(), JavaTypes.DATA_FETCHER_RESULT)) {
                type = type.map(JavaTypes::elementType);
                canBeNull = canBeNull || JavaTypes.isNullableType(type.nullability());
            }
            DeclaredType value = type.map(JavaTypes::unwrapOptional);
            return new Result(value, canBeNull || value.type() != type.type());
        }

        ClassElement type() {
            return declared.type();
        }
    }

    /**
     * What sets an input field: a constructor parameter, or a writable property.
     *
     * @param element the parameter or property
     * @param type    its type
     */
    private record InputTarget(Element element, ClassElement type) {
    }

    /**
     * What the checks of the output types have recorded, apart from the problems.
     *
     * @param checked         the uses of classes for output types that were checked
     * @param checkedTypes    the object types that a class was checked for
     * @param untypedTypes    the types that a map, or a value of a class that is not known, can be
     *                        given for
     * @param fieldProperties the Java property that each field of an object type that no resolver
     *                        method resolves is read from, by the class it is read from and the name
     *                        of the field, as {@code class#field}: the runtime reads the property by
     *                        this name rather than by the GraphQL name its introspection gives it,
     *                        which the annotation processors of the module that compiled the class
     *                        decided. A class names the property of a field the same way whatever
     *                        type it is checked against, so the type is not part of the key: when
     *                        a different property fits for another type, the field is ambiguous
     * @param ambiguousFields the fields of a class read from properties of different names
     * @param warnings        the warnings, given once the whole module is checked, so that a check that
     *                        is undone gives none, and two uses of a generic class give each once
     * @param enums           the enum values that were bound, by input types too
     * @param objectTypes     the object types that classes were bound to
     * @param inputAccess     the access annotations of the classes of input types, and the output types
     *                        that they apply to
     */
    private record Outputs(CheckedUses checked, Set<String> checkedTypes, Set<String> untypedTypes, Map<String, String> fieldProperties,
                           Set<String> ambiguousFields, Set<Warning> warnings, EnumBindings enums, ObjectTypes objectTypes,
                           InputAccessCheck inputAccess) {

        /**
         * @return a copy that shares nothing that a check modifies
         */
        Outputs copy() {
            return new Outputs(checked.copy(), new HashSet<>(checkedTypes), new HashSet<>(untypedTypes),
                    new LinkedHashMap<>(fieldProperties), new HashSet<>(ambiguousFields), new LinkedHashSet<>(warnings),
                    enums.copy(), objectTypes.copy(), inputAccess.copy());
        }
    }

    /**
     * What the checks of the input types have recorded, apart from the problems.
     *
     * @param checked     the uses of classes for input types that were checked
     * @param constructed the classes that {@link #constructedInputs()} gives
     * @param properties  the constructor parameter or writable property that each field of an input
     *                    object type sets, by GraphQL input type, the class it builds, and the name
     *                    of the field, as {@code inputType|class#field}: the runtime sets it from
     *                    the field of this name rather than of the GraphQL name its introspection
     *                    gives it
     * @param ambiguous   the input fields of an input type and class that set constructor parameters
     *                    or properties of different names
     */
    private record Inputs(CheckedUses checked, Set<String> constructed, Map<String, String> properties, Set<String> ambiguous) {

        /**
         * @return a copy that shares nothing that a check modifies
         */
        Inputs copy() {
            return new Inputs(checked.copy(), new TreeSet<>(constructed), new LinkedHashMap<>(properties), new HashSet<>(ambiguous));
        }
    }

    /**
     * A warning, and the element it is about.
     *
     * @param message the message
     * @param element the element
     */
    private record Warning(String message, Element element) {
    }
}
