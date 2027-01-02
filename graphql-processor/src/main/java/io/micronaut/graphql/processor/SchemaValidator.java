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

import graphql.language.EnumTypeDefinition;
import graphql.language.FieldDefinition;
import graphql.language.InputObjectTypeDefinition;
import graphql.language.InputValueDefinition;
import graphql.language.InterfaceTypeDefinition;
import graphql.language.ListType;
import graphql.language.NonNullType;
import graphql.language.NullValue;
import graphql.language.ObjectTypeDefinition;
import graphql.language.OperationTypeDefinition;
import graphql.language.ScalarTypeDefinition;
import graphql.language.Type;
import graphql.language.TypeDefinition;
import graphql.language.TypeName;
import graphql.language.UnionTypeDefinition;
import graphql.schema.idl.TypeDefinitionRegistry;
import graphql.schema.idl.TypeInfo;
import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.graphql.annotation.GraphQLIgnore;
import io.micronaut.graphql.annotation.GraphQLName;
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

import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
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
     * How the messages about a field start, followed by its coordinate.
     */
    private static final String THE_FIELD = "The field ";
    private static final String THE_ARGUMENT = " has the argument ";
    private static final String DATA_FETCHING_ENVIRONMENT = "graphql.schema.DataFetchingEnvironment";
    private static final String VALID = "jakarta.validation.Valid";
    /**
     * How many uses of a class with different type arguments are checked for a type of the schema.
     * A class with a property such as {@code Node<List<T>>} in {@code Node<T>} has no end of them.
     */
    private static final int MAX_USES = 16;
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
    private final ObjectTypes objectTypes;
    private final ScalarTypes scalarTypes;
    /**
     * The fields that the resolver methods of the module and of its dependencies resolve.
     */
    private final Set<String> resolvedFields = new HashSet<>();
    private final Map<String, Map<String, FieldDefinition>> fieldsByType = new HashMap<>();
    /**
     * What the checks have recorded: a check that may be undone records to a copy.
     */
    private Outputs outputs;
    private Inputs inputs = new Inputs(new HashMap<>(), new TreeSet<>());
    private InputAccessCheck inputAccess;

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
        this.outputs = new Outputs(new HashMap<>(), new HashSet<>(), new HashSet<>(), new EnumBindings(registry, files.externalEnumValues(), problems));
        this.objectTypes = new ObjectTypes(context, registry);
        this.inputAccess = new InputAccessCheck(context, problems);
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
        inputAccess.report(!outputs.untypedTypes().isEmpty());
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
            checkCascade(definition.getType(), parameter, parameter.getGenericType(), usage);
            checkInput(definition.getType(), parameter.getGenericType(), usage);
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
            if (JavaTypes.isNamed(parameter.getGenericType(), DATA_FETCHING_ENVIRONMENT)) {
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
        ClassElement value = JavaTypes.unwrapOptional(type);
        nullable = nullable || value != type;
        type = value;
        if (type.getName().equals("void") || type.getName().equals("java.lang.Void") || type.getName().equals("kotlin.Unit")) {
            problems.fail("The resolver of " + coordinate + " returns no value", method, field);
            return;
        }
        checkOutput(field.getType(), type, nullable, new Usage(annotated, field, THE_FIELD + coordinate));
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
            objectTypes.possibleTypes(type).forEach(this::addUntyped);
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
        InputAccessCheck inputAccessBefore = inputAccess;
        outputs = outputs.copy();
        inputs = inputs.copy();
        inputAccess = inputAccess.copy();
        check.run();
        if (problems.size() > found) {
            problems.truncate(found);
            outputs = outputsBefore;
            inputs = inputsBefore;
            inputAccess = inputAccessBefore;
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

    private void checkOutput(Type<?> schemaType, ClassElement type, boolean nullable, Usage usage) {
        if (schemaType instanceof NonNullType nonNull) {
            if (nullable) {
                problems.fail(usage, " is non-null in the schema, but " + type.getName() + " is declared nullable");
                return;
            }
            checkOutput(nonNull.getType(), type, false, usage);
            return;
        }
        if (JavaTypes.isUntyped(type)) {
            ClassElement bound = JavaTypes.upperBound(type);
            if (bound == null || !isExact(bound)) {
                // a class that is not known can have the properties that the bound does not
                addUntyped(TypeInfo.typeInfo(schemaType).getName());
            }
            checkBound(bound, () -> checkOutputType(schemaType, bound, usage));
            return;
        }
        checkOutputType(schemaType, type, usage);
    }

    private void checkOutputType(Type<?> schemaType, ClassElement type, Usage usage) {
        if (schemaType instanceof ListType list) {
            checkOutputList(list, type, usage);
            return;
        }
        checkOutputValue((TypeName) schemaType, type, usage);
    }

    private void checkOutputList(ListType list, ClassElement type, Usage usage) {
        if (!JavaTypes.isCollection(type) && !JavaTypes.isMulti(type)) {
            problems.fail(usage, " is a list in the schema, but " + type.getName() + " is not a collection");
            return;
        }
        ClassElement element = JavaTypes.elementType(type);
        // an element that can be empty is nullable, and its type is the wrapped one
        ClassElement value = JavaTypes.unwrapOptional(element);
        checkOutput(list.getType(), value, value != element || JavaTypes.isNullableType(element), usage.element());
    }

    private void checkOutputValue(TypeName schemaType, ClassElement type, Usage usage) {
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
            checkScalar(scalar.getName(), type, usage);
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
                && (!BUILT_IN_SCALARS.contains(scalar.getName()) || scalarTypes.collectionScalarName(type) != null)) {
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
        if (!isNewUse(outputs.checked(), typeName, type)) {
            return;
        }
        inputAccess.addOutputType(type);
        TypeIntrospection introspection = TypeIntrospection.of(type);
        checkTypeAccess(type, introspection);
        Map<String, PropertyElement> properties = properties(type);
        for (FieldDefinition field : fields(typeName).values()) {
            String coordinate = typeName + "." + field.getName();
            PropertyElement property = properties.get(field.getName());
            String accessProblem = property == null ? null : accessProblem(property, coordinate, introspection);
            if (accessProblem != null) {
                problems.fail(accessProblem, property, field);
            }
            if (resolvedFields.contains(coordinate)) {
                continue;
            }
            if (property == null) {
                problems.fail("No resolver method or property resolves the field " + coordinate + ": " + type.getName()
                        + " has no property " + field.getName() + ", and no @Field method resolves it", type, field);
                continue;
            }
            inputAccess.addOutputProperty(type, property);
            checkProperty(type, property, field, coordinate);
        }
    }

    /**
     * Checks the property of a class that a field is read from.
     */
    private void checkProperty(ClassElement type, PropertyElement property, FieldDefinition field, String coordinate) {
        for (InputValueDefinition argument : field.getInputValueDefinitions()) {
            problems.fail(THE_FIELD + coordinate + THE_ARGUMENT + argument.getName() + ", but is read from the property "
                    + property.getName() + " of " + type.getName() + ", which takes no argument. Resolve the field with a @Field"
                    + " method that has a parameter for it", property, argument);
        }
        ClassElement propertyType = property.getGenericType();
        ClassElement value = JavaTypes.unwrapOptional(propertyType);
        boolean nullable = JavaTypes.isNullable(property, propertyType) || value != propertyType;
        checkOutput(field.getType(), value, nullable, new Usage(property, field, THE_FIELD + coordinate));
    }

    /**
     * Checks that the access annotation of a class, if it has one, is one that the default property
     * fetcher checks when it reads the properties of the class.
     */
    private void checkTypeAccess(ClassElement type, TypeIntrospection introspection) {
        if (JavaTypes.hasAccessAnnotation(type)) {
            String unchecked = introspection.uncheckedAccess();
            String problem = unchecked != null ? unchecked : AccessAnnotations.problem(type.getName(), type);
            if (problem != null) {
                problems.fail(problem, type);
            }
        }
    }

    /**
     * @return why the default property fetcher does not check the access annotation of a property when
     * it reads the property for a field, or {@code null} if it does, or the property has none
     */
    private @Nullable String accessProblem(PropertyElement property, String coordinate, TypeIntrospection type) {
        String missing = AccessAnnotations.missingOnAccessor(property, coordinate, context);
        if (missing == null && !JavaTypes.hasAccessAnnotation(property)) {
            return null;
        }
        String what = "The property " + property.getName() + " of " + type.name();
        if (resolvedFields.contains(coordinate)) {
            return what + " has an access annotation, which has no effect, as a @Field method resolves the field " + coordinate
                    + ". Annotate the method instead";
        }
        if (missing != null) {
            return missing;
        }
        String unchecked = type.uncheckedAccess(what, property.getName());
        return unchecked != null ? unchecked : AccessAnnotations.problem(what, AccessAnnotations.deciding(property));
    }

    /**
     * @param checked  the uses that were checked, by the type of the schema and the class
     * @param typeName the type of the schema
     * @param type     a class that is used for it, whose type arguments can differ between uses
     * @return whether the use is still to be checked
     */
    private static boolean isNewUse(Map<String, Set<String>> checked, String typeName, ClassElement type) {
        Set<String> uses = checked.computeIfAbsent(typeName + "|" + type.getName(), use -> new HashSet<>());
        return uses.size() < MAX_USES && uses.add(JavaTypes.describe(type));
    }

    private static Map<String, Set<String>> copyOf(Map<String, Set<String>> checked) {
        Map<String, Set<String>> copy = new HashMap<>();
        checked.forEach((use, types) -> copy.put(use, new HashSet<>(types)));
        return copy;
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
        if (!isNewUse(outputs.checked(), typeName, type)) {
            return;
        }
        Set<String> possibleTypes = objectTypes.possibleTypes(abstractType);
        Set<String> unmapped = new TreeSet<>(possibleTypes);
        boolean valid = true;
        for (ClassElement implementation : objectTypes.implementations(type, possibleTypes)) {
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
        String objectType = objectTypes.objectType(implementation);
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

    private void checkInput(Type<?> schemaType, ClassElement type, Usage usage) {
        ClassElement javaType = JavaTypes.unwrapInput(type);
        if (schemaType instanceof NonNullType nonNull) {
            checkInputValue(nonNull.getType(), javaType, usage);
            return;
        }
        if (type.isPrimitive() && !type.isArray()) {
            problems.fail(usage, " is nullable in the schema, but bound to the primitive type " + javaType.getName()
                    + ". Use " + boxed(javaType.getName()) + ", or make the argument non-null");
            return;
        }
        if (javaType == type && JavaTypes.excludesNull(usage.at(), type, usage.nested()) && !hasDefault(usage)) {
            problems.fail(usage, " is nullable in the schema, but bound to a " + type.getName() + " that cannot be null. Make it nullable,"
                    + " or make the schema type non-null" + (usage.nested() ? "" : " or give it a default value"));
            return;
        }
        checkInputValue(schemaType, javaType, usage);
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
            return !(definition.getDefaultValue() instanceof NullValue);
        }
        if (!(usage.at() instanceof ParameterElement parameter) || !(parameter.getMethodElement() instanceof ConstructorElement constructor)) {
            return false;
        }
        // only KSP tells which parameters have a default argument
        return parameter instanceof KotlinParameterElement kotlin ? kotlin.hasDefault() : isKotlin(constructor.getDeclaringType());
    }

    private void checkInputValue(Type<?> schemaType, ClassElement javaType, Usage usage) {
        if (JavaTypes.isUntyped(javaType)) {
            ClassElement bound = JavaTypes.upperBound(javaType);
            checkBound(bound, () -> checkInputType(schemaType, bound, usage));
            return;
        }
        checkInputType(schemaType, javaType, usage);
    }

    private void checkInputType(Type<?> schemaType, ClassElement javaType, Usage usage) {
        if (schemaType instanceof ListType list) {
            if (!JavaTypes.isCollection(javaType)) {
                problems.fail(usage, " is a list in the schema, but " + javaType.getName() + " is not a collection");
                return;
            }
            checkInput(list.getType(), JavaTypes.elementType(javaType), usage.element());
            return;
        }
        TypeDefinition<?> typeDefinition = registry.getTypeOrNull(((TypeName) schemaType).getName());
        if (!checkNoCollection(typeDefinition, javaType, usage)) {
            return;
        }
        if (typeDefinition instanceof ScalarTypeDefinition scalar) {
            checkScalar(scalar.getName(), javaType, usage);
        } else if (typeDefinition instanceof EnumTypeDefinition enumType) {
            outputs.enums().checkEnum(enumType, JavaTypes.resolved(javaType), usage);
        } else if (typeDefinition instanceof InputObjectTypeDefinition input) {
            checkInputObject(input.getName(), javaType, usage);
        }
    }

    private void checkInputObject(String typeName, ClassElement type, Usage usage) {
        if (JavaTypes.isMap(type) || !isNewUse(inputs.checked(), typeName, type)) {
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
        inputAccess.addInputType(typeName, type);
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
            inputAccess.addInputField(typeName, type, target.element(), field);
            Usage fieldUsage = new Usage(target.element(), field, "The input field " + typeName + "." + field.getName());
            InputTarget validated = validated(field.getType(), properties, target);
            checkCascade(field.getType(), validated.element(), validated.type(), fieldUsage);
            checkInput(field.getType(), target.type(), fieldUsage);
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
        Set<String> constructedJavaNames = new HashSet<>();
        for (ParameterElement parameter : constructorParameters(type)) {
            // the runtime does not set a property that a parameter has the name of, an ignored one included
            constructedJavaNames.add(parameter.getName());
            PropertyElement property = properties.get(parameter.getName());
            if (parameter.hasAnnotation(GraphQLIgnore.class)
                    || property != null && property.hasAnnotation(GraphQLIgnore.class)) {
                checkIgnoredParameter(parameter, type, typeName);
                continue;
            }
            String name = parameter.stringValue(GraphQLName.class).filter(s -> !s.isEmpty())
                    .or(() -> property == null ? Optional.empty()
                            : property.stringValue(GraphQLName.class).filter(s -> !s.isEmpty()))
                    .orElse(parameter.getName());
            targets.put(name, new InputTarget(parameter, parameter.getGenericType()));
            if (!fields.contains(name)) {
                problems.fail("The constructor parameter " + parameter.getName() + " of " + type.getName()
                        + " has no field in the input type " + typeName, parameter, registry.getTypeOrNull(typeName));
            }
        }
        for (PropertyElement property : properties.values()) {
            String name = JavaTypes.graphQLName(property, property.getName());
            // the runtime never sets an ignored property, so an input field cannot bind to it
            if (!property.isReadOnly() && !constructedJavaNames.contains(property.getName()) && !targets.containsKey(name) && !property.hasAnnotation(GraphQLIgnore.class)) {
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
        if (ScalarTypes.UPLOAD.equals(scalarTypes.customScalarName(usage.at(), type))) {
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

    private static Map<String, PropertyElement> properties(ClassElement type) {
        Map<String, PropertyElement> properties = new HashMap<>();
        for (PropertyElement property : type.getBeanProperties()) {
            if (!property.hasAnnotation(GraphQLIgnore.class) && !property.isWriteOnly()) {
                properties.put(JavaTypes.graphQLName(property, property.getName()), property);
            }
        }
        return properties;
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
     * @param checked      the classes that were checked, by the type of the schema
     * @param checkedTypes the object types that a class was checked for
     * @param untypedTypes the types that a map, or a value of a class that is not known, can be given for
     * @param enums        the enum values that were bound, by input types too
     */
    private record Outputs(Map<String, Set<String>> checked, Set<String> checkedTypes, Set<String> untypedTypes, EnumBindings enums) {

        /**
         * @return a copy that shares nothing that a check modifies
         */
        Outputs copy() {
            return new Outputs(copyOf(checked), new HashSet<>(checkedTypes), new HashSet<>(untypedTypes), enums.copy());
        }
    }

    /**
     * What the checks of the input types have recorded, apart from the problems.
     *
     * @param checked     the classes that were checked, by the type of the schema
     * @param constructed the classes that {@link #constructedInputs()} gives
     */
    private record Inputs(Map<String, Set<String>> checked, Set<String> constructed) {

        /**
         * @return a copy that shares nothing that a check modifies
         */
        Inputs copy() {
            return new Inputs(copyOf(checked), new TreeSet<>(constructed));
        }
    }
}
