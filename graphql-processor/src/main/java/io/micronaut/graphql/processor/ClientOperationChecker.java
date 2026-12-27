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

import graphql.language.Document;
import graphql.language.FragmentDefinition;
import graphql.language.FragmentSpread;
import graphql.language.ListType;
import graphql.language.Node;
import graphql.language.NonNullType;
import graphql.language.OperationDefinition;
import graphql.language.Type;
import graphql.language.TypeName;
import graphql.language.VariableDefinition;
import graphql.schema.GraphQLEnumType;
import graphql.schema.GraphQLEnumValueDefinition;
import graphql.schema.GraphQLInputObjectField;
import graphql.schema.GraphQLInputObjectType;
import graphql.schema.GraphQLInputType;
import graphql.schema.GraphQLList;
import graphql.schema.GraphQLNamedType;
import graphql.schema.GraphQLNonNull;
import graphql.schema.GraphQLScalarType;
import graphql.schema.GraphQLSchema;
import graphql.schema.GraphQLType;
import graphql.schema.GraphQLTypeUtil;
import graphql.schema.idl.TypeInfo;
import graphql.schema.idl.ScalarInfo;
import io.micronaut.core.annotation.AnnotationValue;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.GenericPlaceholderElement;
import io.micronaut.inject.ast.Element;
import io.micronaut.inject.ast.ElementQuery;
import io.micronaut.inject.ast.EnumConstantElement;
import io.micronaut.inject.ast.EnumElement;
import io.micronaut.inject.ast.FieldElement;
import io.micronaut.inject.ast.MethodElement;
import io.micronaut.inject.ast.ParameterElement;
import io.micronaut.inject.ast.PrimitiveElement;
import io.micronaut.inject.ast.PropertyElement;
import io.micronaut.inject.visitor.VisitorContext;
import org.jspecify.annotations.Nullable;

import java.lang.annotation.Annotation;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Checks a method of a GraphQL client against its operation: its parameters against the
 * variables, its {@code @Header} bindings, and its return type against the selected fields
 * (delegated to {@link ClientSelectionChecker}).
 *
 * @since 6.0.0
 */
final class ClientOperationChecker {

    static final Set<String> VOID = Set.of("void", "java.lang.Void", "kotlin.Unit");

    static final String SERDEABLE = "io.micronaut.serde.annotation.Serdeable";
    static final String SERIALIZABLE = "io.micronaut.serde.annotation.Serdeable$Serializable";
    static final String DESERIALIZABLE = "io.micronaut.serde.annotation.Serdeable$Deserializable";
    private static final String DATABIND_MAPPER = "io.micronaut.jackson.databind.JacksonDatabindMapper";
    private static final String JSON_IGNORE = "com.fasterxml.jackson.annotation.JsonIgnore";
    private static final String JSON_VALUE = "com.fasterxml.jackson.annotation.JsonValue";
    private static final String JSON_INCLUDE = "com.fasterxml.jackson.annotation.JsonInclude";
    private static final Set<String> INCLUSIONS_WITHOUT_ABSENT = Set.of("NON_ABSENT", "NON_EMPTY", "NON_DEFAULT");
    private static final String JSON_NODE = "io.micronaut.json.tree.JsonNode";
    private static final int MAX_GENERIC_DEPTH = 2;

    private final VisitorContext context;
    private final @Nullable GraphQLSchema schema;
    private final OperationDefinition operation;
    private final MethodElement method;
    private final SerdeImports serdeImports;
    // whether Micronaut Serialization writes and reads the classes: with Jackson Databind there too,
    // which needs none of its annotations and has its own inclusion, either may
    private final boolean serde;
    private final boolean databind;
    private final Set<String> checkedInputs = new HashSet<>();
    // the classes that are warned of as the names of their properties are not known
    private final Set<String> unnamed = new HashSet<>();
    /**
     * The list depths of the input types, computed once for all the input objects that the operation's
     * variables hold, which share the components of the graph of input types.
     */
    private final ListDepths listDepths = new ListDepths();
    // the type arguments with which each input type is being checked against each generic class
    // on the validation path, as the lengths of their descriptions, innermost last
    private final Map<String, Deque<Integer>> activeInputs = new HashMap<>();
    // by package
    private final Map<String, List<AnnotationValue<Annotation>>> serdeImportsOf = new HashMap<>();
    // by package
    private final Map<String, List<ClassElement>> classesOf = new HashMap<>();
    private final ClientSelectionChecker selectionChecker;
    private final @Nullable ClientTypenames typenames;
    private boolean failed;

    ClientOperationChecker(VisitorContext context, @Nullable GraphQLSchema schema, String text, Document document, OperationDefinition operation,
                           MethodElement method, SerdeImports serdeImports) {
        this.context = context;
        this.schema = schema;
        this.operation = operation;
        this.method = method;
        this.serdeImports = serdeImports;
        Map<String, FragmentDefinition> fragments = new HashMap<>();
        for (FragmentDefinition fragment : document.getDefinitionsOfType(FragmentDefinition.class)) {
            fragments.put(fragment.getName(), fragment);
        }
        this.databind = context.getClassElement(DATABIND_MAPPER).isPresent();
        this.serde = !databind && context.getClassElement(SERDEABLE).isPresent();
        this.selectionChecker = new ClientSelectionChecker(this, schema, operation, method, fragments, sharedFragments(document));
        this.typenames = schema == null ? null : new ClientTypenames(selectionChecker, this, schema, text);
    }

    /**
     * @return what the client needs at runtime, or null if the method does not match its operation
     */
    @Nullable Result check() {
        if (schema == null) {
            selectionChecker.checkFragmentCycles();
        }
        Variables variables = checkVariables();
        List<String> path = selectionChecker.checkResult(typenames);
        if (failed || path == null) {
            return null;
        }
        return new Result(variables.names(), variables.defaulted(), variables.headerParameters(), path, selectionChecker.isElements(),
            typenames == null ? null : typenames.changedText());
    }

    /**
     * @return whether the return type of the method matches the operation, to which {@code __typename} has been added
     */
    boolean checkChanged() {
        return selectionChecker.checkResult(null) != null && !failed;
    }

    /**
     * @return the names of the fragments that a document spreads more than once
     */
    private static Set<String> sharedFragments(Document document) {
        Set<String> spread = new HashSet<>();
        Set<String> shared = new HashSet<>();
        Deque<Node<?>> nodes = new ArrayDeque<>(List.of(document));
        while (!nodes.isEmpty()) {
            Node<?> node = nodes.pop();
            if (node instanceof FragmentSpread fragment && !spread.add(fragment.getName())) {
                shared.add(fragment.getName());
            }
            node.getChildren().forEach(nodes::push);
        }
        return shared;
    }

    private Variables checkVariables() {
        Map<String, VariableDefinition> definitions = new LinkedHashMap<>();
        for (VariableDefinition definition : operation.getVariableDefinitions()) {
            definitions.put(definition.getName(), definition);
        }
        ParameterElement[] parameters = method.getParameters();
        String[] names = new String[parameters.length];
        String[] headerParameters = new String[parameters.length];
        Map<String, ParameterElement> bound = new HashMap<>();
        for (int i = 0; i < parameters.length; i++) {
            ParameterElement parameter = parameters[i];
            String headerName = headerName(parameter);
            if (headerName != null && parameter.hasAnnotation(GraphQLClientVisitor.GRAPHQL_VARIABLE)) {
                fail("The parameter " + parameter.getName() + " of " + describe()
                    + " cannot be annotated with both @Header and @GraphQLVariable");
                headerParameters[i] = "";
                names[i] = "";
                continue;
            }
            String name = headerName == null ? bind(parameter, definitions, bound) : null;
            headerParameters[i] = headerName == null ? "" : headerName;
            names[i] = name == null ? "" : name;
        }
        return new Variables(List.of(names), checkUnbound(definitions.values(), bound.keySet()), List.of(headerParameters));
    }

    /**
     * Checks that a parameter binds each of the variables that are required.
     *
     * @return the names of the variables that have a default value
     */
    private List<String> checkUnbound(Collection<VariableDefinition> definitions, Set<String> bound) {
        List<String> defaulted = new ArrayList<>();
        for (VariableDefinition definition : definitions) {
            if (definition.getDefaultValue() != null) {
                defaulted.add(definition.getName());
            } else if (definition.getType() instanceof NonNullType && !bound.contains(definition.getName())) {
                fail("The variable $" + definition.getName() + " of the operation of " + describe() + " is required, but no"
                    + " parameter binds it. Add a parameter named " + definition.getName() + ", or annotated with @GraphQLVariable(\""
                    + definition.getName() + "\")");
            }
        }
        return defaulted;
    }

    /**
     * @return the name of the header that a parameter gives, or null if it is not annotated with {@code @Header}
     */
    private static @Nullable String headerName(ParameterElement parameter) {
        var annotations = parameter.getAnnotationMetadata().getAnnotationValuesByName(GraphQLClientVisitor.HTTP_HEADER);
        if (annotations.isEmpty()) {
            return null;
        }
        var annotation = annotations.get(0);
        return annotation.stringValue("name").filter(s -> !s.isBlank())
            .or(() -> annotation.stringValue().filter(s -> !s.isBlank()))
            .orElse(parameter.getName());
    }

    /**
     * Binds a parameter to the variable it is named after, and checks its type.
     *
     * @return the name of the variable, or null if there is none to bind
     */
    private @Nullable String bind(ParameterElement parameter, Map<String, VariableDefinition> definitions,
                                  Map<String, ParameterElement> bound) {
        String name = parameter.stringValue(GraphQLClientVisitor.GRAPHQL_VARIABLE).filter(s -> !s.isBlank())
            .map(s -> s.startsWith("$") ? s.substring(1) : s)
            .orElse(parameter.getName());
        VariableDefinition definition = definitions.get(name);
        if (definition == null) {
            fail("The parameter " + parameter.getName() + " of " + describe() + " binds the variable $" + name
                + ", which the operation does not declare. " + (definitions.isEmpty() ? "The operation has no variables"
                : "Its variables are $" + String.join(", $", definitions.keySet())) + ". Rename the parameter, or annotate it"
                + " with @GraphQLVariable");
            return null;
        }
        ParameterElement previous = bound.put(name, parameter);
        if (previous != null) {
            fail("The parameters " + previous.getName() + " and " + parameter.getName() + " of " + describe()
                + " both bind the variable $" + name);
            return null;
        }
        checkVariable(definition, parameter);
        return name;
    }

    private void checkVariable(VariableDefinition definition, ParameterElement parameter) {
        ClassElement type = parameter.getGenericType();
        boolean nullable = JavaTypes.isNullable(parameter, type);
        ClassElement present = presentType(type);
        if (present != null) {
            type = present;
            nullable = true;
        }
        String what = "The variable $" + definition.getName();
        // a null argument of a variable with a default value is left out, so that the default applies,
        // but the null of an InputValue is sent
        boolean defaulted = definition.getDefaultValue() != null && !JavaTypes.isNamed(parameter.getGenericType(), JavaTypes.INPUT_VALUE);
        if (schema == null) {
            if (ScalarTypes.UPLOAD.equals(TypeInfo.typeInfo(definition.getType()).getName())) {
                failUpload(what);
            } else if (definition.getType() instanceof NonNullType && nullable && !defaulted) {
                fail(what + " is non-null, but the parameter " + parameter.getName() + " of " + describe() + " is declared nullable");
            }
            return;
        }
        GraphQLType variableType = schemaType(definition.getType());
        if (variableType instanceof GraphQLInputType input) {
            // the default makes the argument optional, not the value it is written as when it is there
            checkInput(input, type, nullable && !defaulted, what, "the parameter " + parameter.getName());
        }
    }

    private @Nullable GraphQLType schemaType(Type<?> type) {
        if (type instanceof NonNullType nonNull) {
            GraphQLType wrapped = schemaType(nonNull.getType());
            return wrapped == null ? null : GraphQLNonNull.nonNull(wrapped);
        }
        if (type instanceof ListType list) {
            GraphQLType wrapped = schemaType(list.getType());
            return wrapped == null ? null : GraphQLList.list(wrapped);
        }
        return schema.getType(((TypeName) type).getName());
    }

    private void checkInput(GraphQLInputType schemaType, ClassElement type, boolean nullable, String what, String javaWhat) {
        if (GraphQLTypeUtil.unwrapAll(schemaType) instanceof GraphQLScalarType scalar && ScalarTypes.UPLOAD.equals(scalar.getName())) {
            failUpload(what);
            return;
        }
        Written written = written(type, nullable, javaWhat);
        if (!(schemaType instanceof GraphQLNonNull nonNull)) {
            checkInputValue(schemaType, written.type(), what, written.what());
        } else if (written.nullable()) {
            fail(what + " is non-null in the schema, but " + written.what() + " of " + describe() + " is declared nullable");
        } else {
            checkInput((GraphQLInputType) nonNull.getWrappedType(), written.type(), false, what, written.what());
        }
    }

    private void failUpload(String what) {
        fail(what + " takes an Upload, but a @GraphQLClient does not support uploads: it sends its requests as JSON. Send the file in a"
            + " multipart request with an HTTP client");
    }

    /**
     * An optional is written as its value, or null when it is empty, an {@code InputValue} as its
     * value, which may be null, and a type with a
     * {@code @JsonValue} member as the value of that member, which may be null.
     */
    private static Written written(ClassElement type, boolean nullable, String what) {
        Set<String> seen = new HashSet<>();
        Written written = new Written(type, nullable, what);
        for (Written next = written; next != null; next = unwrapped(written, seen)) {
            written = next;
        }
        return written;
    }

    private static @Nullable Written unwrapped(Written value, Set<String> seen) {
        ClassElement type = value.type();
        ClassElement present = presentType(type);
        if (present != null) {
            return new Written(present, true, value.what());
        }
        boolean mayHaveMember = isBean(type) || type.isEnum() && !type.isArray();
        Element member = mayHaveMember && seen.add(type.getName()) ? jsonValue(type) : null;
        if (member == null) {
            return null;
        }
        ClassElement memberType = member instanceof MethodElement method ? method.getGenericReturnType()
            : ((FieldElement) member).getGenericType();
        return new Written(memberType, value.nullable() || JavaTypes.isNullable(member, memberType),
            "the @JsonValue " + member.getName() + " of " + value.what());
    }

    private void checkInputValue(GraphQLInputType schemaType, ClassElement type, String what, String javaWhat) {
        if (isUntyped(type)) {
            return;
        }
        boolean collection = JavaTypes.isCollection(type);
        boolean bytes = isBytes(type);
        // the JSON of a scalar that the service defines may be an array
        if (collection && !(schemaType instanceof GraphQLList) && !isCustomScalar(schemaType)) {
            fail(what + " is not a list in the schema, but " + javaWhat + " of " + describe() + " is a collection, "
                + (type.isArray() ? JavaTypes.describe(type) : type.getName()));
            return;
        }
        switch (schemaType) {
            case GraphQLList ignored when bytes -> fail(what + " is a list in the schema, but " + javaWhat + " of " + describe()
                + " is a byte[], which the client writes as one Base64 text. Use a List of its elements");
            case GraphQLList list when collection -> {
                ClassElement element = JavaTypes.elementType(type);
                checkInput((GraphQLInputType) list.getWrappedType(), element, JavaTypes.isNullableType(element), what + " element",
                    javaWhat + " element");
            }
            case GraphQLList ignored -> fail(what + " is a list in the schema, but " + javaWhat + " of " + describe() + " is a "
                + type.getName() + ", which is not a collection");
            case GraphQLScalarType scalar -> checkScalarInput(scalar, type, what, javaWhat);
            case GraphQLEnumType enumType -> checkEnumInput(enumType, type, what, javaWhat);
            case GraphQLInputObjectType inputType when !JavaTypes.isMap(type) -> checkInputObject(inputType, type, what);
            default -> {
                // the keys of a map are only known when it is sent
            }
        }
    }

    private void checkEnumInput(GraphQLEnumType enumType, ClassElement type, String what, String javaWhat) {
        if (type.isEnum()) {
            Set<String> values = enumValues(enumType);
            for (String constant : enumConstants(type)) {
                if (!values.contains(constant)) {
                    fail(what + " is the enum " + enumType.getName() + ", which has no value " + constant + " for the constant "
                        + constant + " of " + type.getName());
                }
            }
        } else if (!type.getName().equals("java.lang.String")) {
            fail(mismatch(what + " is the enum ", enumType, javaWhat) + " of " + describe()
                + " is a " + type.getName() + ", which is neither an enum nor a String");
        }
    }

    /**
     * @return the start of the message about a Java type that does not match the type of the schema
     */
    private static String mismatch(String whatIs, GraphQLNamedType schemaType, String javaWhat) {
        return whatIs + schemaType.getName() + " in the schema, but " + javaWhat;
    }

    private static String scalarMismatch(String what, GraphQLScalarType scalar, String javaWhat) {
        return mismatch(what + " has the type ", scalar, javaWhat);
    }

    private void checkInputObject(GraphQLInputObjectType inputType, ClassElement type, String what) {
        if (!isBean(type)) {
            fail(mismatch(what + " is the input type ", inputType, type.getName()) + " is not a class with properties");
            return;
        }
        String described = JavaTypes.describe(type);
        // a recursive type whose properties wrap its type argument, such as
        // List<Tree<List<T>>> children, has longer type arguments at every level: it is checked
        // to the second level that grows them, below which the levels repeat the same checks. A
        // type with several type arguments may pass a grown one on to another at each level, as
        // Link<B, C, List<String>> next does, so that it takes a level for each of the others to
        // reach the first: as many more levels are checked. A level that wraps a type argument in a
        // list, as Link<List<T>> next does, adds a dimension to a value, which a field that is a list
        // of lists in the schema still takes, so as many more levels are checked as the deepest list
        // of the input type's fields has dimensions. Type arguments that do not grow, such as those
        // of Link<Link<Integer>> next, which unwraps one at every level, are of a finite number, so
        // they are all checked
        String generic = inputType.getName() + "|" + type.getName();
        Deque<Integer> active = activeInputs.computeIfAbsent(generic, key -> new ArrayDeque<>());
        int depth = MAX_GENERIC_DEPTH + Math.max(0, type.getTypeArguments().size() - 1) + listDepth(inputType);
        if (!active.isEmpty() && described.length() > active.peekLast() && growing(active) >= depth) {
            return;
        }
        // the type with its type arguments, as the properties of Box<String> and of Box<Integer> differ
        if (!checkedInputs.add(inputType.getName() + "|" + described)) {
            if (active.isEmpty()) {
                activeInputs.remove(generic);
            }
            return;
        }
        active.addLast(described.length());
        try {
            checkInputProperties(inputType, type, what);
        } finally {
            active.removeLast();
            if (active.isEmpty()) {
                activeInputs.remove(generic);
            }
        }
    }

    /**
     * @return how many lists the deepest list among the fields of an input type nests, those of
     * the input types it holds included, such as 2 for a field of the type {@code [[String]]}, or
     * for a field whose input type has one; for input types that refer to each other, a bound
     */
    private int listDepth(GraphQLInputObjectType inputType) {
        return listDepths.of(inputType);
    }

    /**
     * @return how many of the levels on the validation path grew the type arguments of the level
     * above them
     */
    private static int growing(Deque<Integer> active) {
        int growing = 0;
        Integer previous = null;
        for (Integer length : active) {
            if (previous != null && length > previous) {
                growing++;
            }
            previous = length;
        }
        return growing;
    }

    private void checkInputProperties(GraphQLInputObjectType inputType, ClassElement type, String what) {
        if (!isSerializable(type)) {
            requireImport(type, what + " has the input type " + inputType.getName() + ", whose value " + type.getName()
                + " the client writes with Micronaut Serialization, but it is not annotated with @Serdeable");
        }
        JsonNames names = JsonNames.written(type, databind);
        WrittenProperties written = new WrittenProperties();
        for (PropertyElement property : JavaTypes.beanProperties(type)) {
            if (!property.isWriteOnly() && !isIgnored(property)) {
                checkInputProperty(inputType, type, property, names, written);
            }
        }
        if (inputType.isOneOf() && serde) {
            checkOneOf(inputType, type, written.names.size() + written.withoutName > 1, written.always);
        }
        if (written.withoutName > 0) {
            warnOfNames(type, names, "the fields of the input type " + inputType.getName());
        } else {
            checkRequiredFields(inputType, type, written.names);
        }
    }

    private void checkInputProperty(GraphQLInputObjectType inputType, ClassElement type, PropertyElement property, JsonNames names,
                                    WrittenProperties written) {
        ClassElement propertyType = resolved(property.getGenericType(), type);
        boolean nullable = JavaTypes.isNullable(property, propertyType);
        String name = names.of(property, property.getName());
        if (name == null) {
            written.withoutName++;
        } else {
            written.names.add(name);
            GraphQLInputObjectField field = inputType.getField(name);
            if (field == null) {
                fail("The property " + property.getName() + " of " + type.getName()
                    + (name.equals(property.getName()) ? "" : ", whose JSON name is " + name + ",") + " has no field in the input type "
                    + inputType.getName() + ", which the service rejects. Its fields are " + inputFieldNames(inputType));
                return;
            }
            checkInput(field.getType(), propertyType, nullable, "The input field " + inputType.getName() + "." + name,
                "the property " + property.getName() + " of " + type.getSimpleName());
        }
        if (!isLeftOutWithoutValue(property, propertyType, type)) {
            written.always.put(property.getName(), nullable || presentType(propertyType) != null);
        }
    }

    /**
     * Warns, once for each class, that the names of its properties are not checked.
     *
     * @param type    the class
     * @param names   the names of its properties
     * @param against what they would be checked against, for the message
     */
    void warnOfNames(ClassElement type, JsonNames names, String against) {
        if (unnamed.add(type.getName())) {
            warn("The properties of " + type.getName() + " are not checked against " + against + ": their JSON names depend on "
                + names.unknown() + ". Those that @JsonProperty names are checked");
        }
    }

    /**
     * @return whether the application may have Jackson Databind write and read its classes, though
     * Micronaut Serialization is on the class path too
     */
    boolean isDatabind() {
        return databind;
    }

    /**
     * @return whether Micronaut Serialization, and no other mapper, writes and reads the classes
     */
    boolean isSerde() {
        return serde;
    }

    /**
     * @param several       whether the type has several properties
     * @param alwaysWritten the properties that are written without a value too, and whether they may have none
     */
    private void checkOneOf(GraphQLInputObjectType inputType, ClassElement type, boolean several, Map<String, Boolean> alwaysWritten) {
        alwaysWritten.forEach((property, mayHaveNoValue) -> {
            // the only property of a class is the one field, unless it may have no value
            if (several || mayHaveNoValue) {
                fail("The property " + property + " of " + type.getName() + " is written even when it has no value,"
                    + " but the input type " + inputType.getName() + " is a @oneOf type, which takes exactly one field, not null."
                    + " Leave out the properties without a value with @JsonInclude(JsonInclude.Include.NON_NULL), or with NON_ABSENT"
                    + " for an Optional, and use no primitive type");
            }
        });
    }

    private void checkRequiredFields(GraphQLInputObjectType inputType, ClassElement type, Set<String> written) {
        for (GraphQLInputObjectField field : inputType.getFieldDefinitions()) {
            if (GraphQLTypeUtil.isNonNull(field.getType()) && !field.hasSetDefaultValue() && !written.contains(field.getName())) {
                fail("The input type " + inputType.getName() + " has the required field " + field.getName() + ", which "
                    + type.getName() + " has no property for");
            }
        }
    }

    /**
     * @return whether Micronaut Serialization leaves out a property that has no value, by its own
     * inclusion or that of its class, rather than write a null
     */
    private static boolean isLeftOutWithoutValue(PropertyElement property, ClassElement propertyType, ClassElement owner) {
        if (JavaTypes.isNamed(propertyType, JavaTypes.INPUT_VALUE)) {
            // left out when it is omitted, whatever the inclusion
            return true;
        }
        String inclusion = property.stringValue(JSON_INCLUDE).or(() -> owner.stringValue(JSON_INCLUDE)).orElse("ALWAYS");
        return !propertyType.isPrimitive()
            // NON_NULL writes an empty Optional, which is not null, as null
            && (INCLUSIONS_WITHOUT_ABSENT.contains(inclusion) || "NON_NULL".equals(inclusion) && presentType(propertyType) == null);
    }

    /**
     * @return the type of a property of {@code owner}, with the type arguments of {@code owner} in
     * place of its type variables, so that the property {@code T value} of {@code Box<Integer>}
     * is checked as an {@code Integer}
     */
    private static ClassElement resolved(ClassElement propertyType, ClassElement owner) {
        Map<String, ClassElement> arguments = owner.getTypeArguments();
        if (arguments.isEmpty()) {
            return propertyType;
        }
        if (propertyType instanceof GenericPlaceholderElement placeholder) {
            return substituted(placeholder, arguments);
        }
        if (propertyType.getTypeArguments().isEmpty()) {
            // not generic, such as an enum, which a copy would not keep as one
            return propertyType;
        }
        // what the function returns for the type itself, which is never null
        return Objects.requireNonNull(propertyType.foldBoundGenericTypes(t -> t instanceof GenericPlaceholderElement placeholder
            ? substituted(placeholder, arguments) : t));
    }

    /**
     * @return the type argument of a type variable, with the array dimensions that the property
     * declares on the variable, so that the property {@code T[] values} of {@code Batch<String>}
     * is checked as a {@code String[]}
     */
    private static ClassElement substituted(GenericPlaceholderElement placeholder, Map<String, ClassElement> arguments) {
        ClassElement argument = arguments.get(placeholder.getVariableName());
        if (argument == null) {
            return placeholder;
        }
        // the dimensions of the placeholder may include those of the type argument it resolves to,
        // such as String[] for the T of Box<String[]>: only those it declares itself are added
        int declared = placeholder.getArrayDimensions()
            - placeholder.getResolved().map(ClassElement::getArrayDimensions).orElse(0);
        ClassElement substituted = argument;
        for (int i = 0; i < declared; i++) {
            substituted = substituted.toArray();
        }
        return substituted;
    }

    private static String inputFieldNames(GraphQLInputObjectType type) {
        List<String> names = new ArrayList<>();
        for (GraphQLInputObjectField field : type.getFieldDefinitions()) {
            names.add(field.getName());
        }
        return String.join(", ", names);
    }

    boolean isSerializable(ClassElement type) {
        return !serde || type.hasStereotype(SERDEABLE) || type.hasStereotype(SERIALIZABLE);
    }

    /**
     * @return the mixins that a {@code @SerdeImport} in the package of the client or of the type gives the type
     */
    Stream<ClassElement> mixins(ClassElement type) {
        return Stream.of(method.getOwningType().getPackageName(), type.getPackageName()).distinct()
            .flatMap(name -> serdeImportsOf.computeIfAbsent(name, this::serdeImports).stream())
            .filter(serdeImport -> serdeImport.stringValue().filter(type.getName()::equals).isPresent())
            .flatMap(serdeImport -> serdeImport.stringValue("mixin").flatMap(this::classElement).stream());
    }

    private List<AnnotationValue<Annotation>> serdeImports(String packageName) {
        return Stream.of(context.getClassElements(packageName, GraphQLClientVisitor.SERDE_IMPORT, GraphQLClientVisitor.SERDE_IMPORT_REPEATED))
            .flatMap(type -> type.getAnnotationMetadata().getAnnotationValuesByName(GraphQLClientVisitor.SERDE_IMPORT).stream()).toList();
    }

    /**
     * @return the classes in the package of a type
     */
    List<ClassElement> packageClasses(ClassElement type) {
        return classesOf.computeIfAbsent(type.getPackageName(), name -> List.of(context.getClassElements(name, "*")));
    }

    Optional<ClassElement> classElement(String name) {
        return context.getClassElement(name).or(() -> context.getClassElement(name.replace('$', '.')));
    }

    boolean isDeserializable(ClassElement type) {
        return !serde || type.hasStereotype(SERDEABLE) || type.hasStereotype(DESERIALIZABLE);
    }

    /**
     * A type that is not annotated for Micronaut Serialization needs a {@code @SerdeImport}, which
     * may be on a class visited later: the check of the type goes on, and the import is checked
     * once every class has been visited.
     *
     * @param type    the type
     * @param message the failure if no {@code @SerdeImport} imports it
     */
    void requireImport(ClassElement type, String message) {
        serdeImports.require(type.getName(), message, method);
    }

    void checkScalar(GraphQLScalarType scalar, ClassElement type, String what, String javaWhat) {
        if (!mapsTo(scalar.getName(), type)) {
            fail(scalarMismatch(what, scalar, javaWhat) + " is " + type.getName() + ", which it does not map to");
        }
    }

    /**
     * The JSON mapper of the client reads and writes its values, where a service takes the
     * {@code toString()} of an object for a {@code String}. Which classes the mapper reads and
     * writes as a text is not known here, nor is the JSON of a scalar that a service defines,
     * whatever its name: a {@code DateTime} may be a number.
     */
    private static boolean mapsTo(String scalar, ClassElement type) {
        return switch (scalar) {
            case ScalarTypes.INT, ScalarTypes.FLOAT, ScalarTypes.BOOLEAN -> ScalarChecks.accepts(scalar, type);
            case ScalarTypes.STRING, ScalarTypes.ID -> !JavaTypes.isMap(type) && !ScalarChecks.accepts(ScalarTypes.BOOLEAN, type);
            default -> true;
        };
    }

    /**
     * Checks that a type that a value of a built-in scalar is read into holds every value of the
     * scalar, as {@link #checkScalarInput} checks that the scalar takes every value a type is
     * written as: a type that cannot hold them fails the build, and one that holds only some of
     * them, which the JSON mapper converts, is warned of.
     *
     * @param scalar   the scalar of the field
     * @param type     the type its value is read into
     * @param what     what has the scalar, for messages
     * @param javaWhat what has the type, for messages
     */
    void checkScalarOutput(GraphQLScalarType scalar, ClassElement type, String what, String javaWhat) {
        String name = type.isArray() ? "" : type.getName();
        OutputKind kind = OutputKind.of(name);
        if (kind == OutputKind.DOUBLE && "Int".equals(scalar.getName())) {
            // a double, as each type of its kind, holds every 32-bit integer exactly
            return;
        }
        Misfit misfit = kind == null ? null : misfit(scalar.getName(), kind);
        if (misfit == null) {
            checkScalar(scalar, type, what, javaWhat);
            return;
        }
        String message = scalarMismatch(what, scalar, javaWhat) + " is " + type.getName() + ", " + misfit.problem();
        if (misfit.holdsSome()) {
            warn(message);
        } else {
            fail(message);
        }
    }

    private static @Nullable Misfit misfit(String scalar, OutputKind kind) {
        return switch (scalar) {
            case "Int" -> switch (kind) {
                case SMALL -> new Misfit("which cannot hold every Int, a 32-bit integer. Use int or Integer", false);
                case FLOAT -> new Misfit("which holds integers exactly only up to 2^24, so a larger Int is rounded. Use int, long"
                    + " or double", true);
                default -> null;
            };
            case "Float" -> switch (kind) {
                case SMALL, INT, LONG -> new Misfit("which cannot hold a Float with a fraction. Use double, Double or BigDecimal", false);
                case FLOAT -> new Misfit("which rounds a Float, a double-precision number. Use double, Double or BigDecimal", true);
                default -> null;
            };
            case "ID" -> switch (kind) {
                case SMALL, INT, FLOAT, DOUBLE -> new Misfit("which cannot hold every ID: the service writes an ID as a string,"
                    + " which may be any text, or an integer beyond 32 bits. Use String", false);
                case LONG -> new Misfit("which reads an ID only when it is an integer: the service writes an ID as a string,"
                    + " which may be any text. Use String", true);
                case CHAR -> new Misfit("which reads an ID only when it is one character. Use String", true);
            };
            case "String" -> kind == OutputKind.CHAR
                ? new Misfit("which reads a String only when it is one character. Use String", true)
                : new Misfit("which reads a String only when it is a number. Use String", true);
            default -> null;
        };
    }

    private void checkScalarInput(GraphQLScalarType scalar, ClassElement type, String what, String javaWhat) {
        boolean builtIn = ScalarInfo.isGraphqlSpecifiedScalar(scalar);
        if (builtIn && isBean(type)) {
            fail(scalarMismatch(what, scalar, javaWhat) + " of " + describe() + " is " + type.getName()
                + ", which the client writes as an object. Pass a scalar value, or a type with a @JsonValue");
            return;
        }
        JsonKind kind = JsonKind.of(type);
        if (kind == null || !builtIn) {
            checkScalar(scalar, type, what, javaWhat);
            return;
        }
        ScalarInput input = switch (scalar.getName()) {
            case "String" -> new ScalarInput("A String takes a JSON string", Set.of(JsonKind.STRING));
            case "Int" -> new ScalarInput("An Int takes an integral number within 32 bits", Set.of(JsonKind.INT));
            case "Float" -> new ScalarInput("A Float takes a JSON number", Set.of(JsonKind.INT, JsonKind.INTEGER, JsonKind.NUMBER));
            case "Boolean" -> new ScalarInput("A Boolean takes true or false", Set.of(JsonKind.BOOLEAN));
            default -> new ScalarInput("An ID takes a JSON string or an integral number",
                Set.of(JsonKind.STRING, JsonKind.INT, JsonKind.INTEGER));
        };
        if (!input.kinds().contains(kind)) {
            fail(scalarMismatch(what, scalar, javaWhat) + " of " + describe() + " is " + type.getName()
                + ", which the client writes as " + kind.description + ". " + input.description());
        }
    }

    private enum JsonKind {
        STRING("a JSON string"),
        INT("an integral JSON number within 32 bits"),
        INTEGER("an integral JSON number, which may not fit in 32 bits"),
        NUMBER("a JSON number, which may not be integral"),
        BOOLEAN("a JSON boolean");

        private static final Set<String> STRINGS = Set.of("char", "java.lang.Character", "java.util.UUID");
        private static final Set<String> INTS = Set.of("int", "short", "byte", "java.lang.Integer", "java.lang.Short", "java.lang.Byte");
        private static final Set<String> INTEGERS = Set.of("long", "java.lang.Long", "java.math.BigInteger");
        private static final Set<String> NUMBERS = Set.of("float", "double", "java.lang.Float", "java.lang.Double",
            "java.math.BigDecimal", "java.lang.Number");
        private static final Set<String> BOOLEANS = Set.of("boolean", "java.lang.Boolean");

        private final String description;

        JsonKind(String description) {
            this.description = description;
        }

        static @Nullable JsonKind of(ClassElement type) {
            if (type.isArray()) {
                return null;
            }
            String name = type.getName();
            if (type.isEnum() || STRINGS.contains(name) || type.isAssignable(CharSequence.class)) {
                return STRING;
            } else if (INTS.contains(name)) {
                return INT;
            } else if (INTEGERS.contains(name)) {
                return INTEGER;
            } else if (NUMBERS.contains(name)) {
                return NUMBER;
            } else if (BOOLEANS.contains(name)) {
                return BOOLEAN;
            }
            return null;
        }
    }

    private static @Nullable ClassElement presentType(ClassElement type) {
        if (type.isArray()) {
            return null;
        }
        return switch (type.getName()) {
            case JavaTypes.OPTIONAL, JavaTypes.INPUT_VALUE -> JavaTypes.elementType(type);
            case "java.util.OptionalInt" -> PrimitiveElement.INT;
            case "java.util.OptionalLong" -> PrimitiveElement.LONG;
            case "java.util.OptionalDouble" -> PrimitiveElement.DOUBLE;
            default -> null;
        };
    }

    static Set<String> enumValues(GraphQLEnumType type) {
        Set<String> values = new LinkedHashSet<>();
        for (GraphQLEnumValueDefinition value : type.getValues()) {
            values.add(value.getName());
        }
        return values;
    }

    static List<String> enumConstants(ClassElement type) {
        List<String> constants = new ArrayList<>();
        if (type instanceof EnumElement enumElement) {
            for (EnumConstantElement constant : enumElement.elements()) {
                String explicit = JsonNames.explicit(constant);
                constants.add(explicit == null ? constant.getName() : explicit);
            }
        }
        return constants;
    }

    static boolean isBean(ClassElement type) {
        String name = type.getName();
        return !type.isPrimitive() && !type.isEnum() && !type.isArray() && !name.startsWith("java.") && !name.startsWith("kotlin.");
    }

    private static @Nullable Element jsonValue(ClassElement type) {
        for (MethodElement m : type.getEnclosedElements(ElementQuery.ALL_METHODS.onlyInstance()
            .annotated(a -> a.hasAnnotation(JSON_VALUE)))) {
            if (m.booleanValue(JSON_VALUE).orElse(true) && m.getParameters().length == 0) {
                return m;
            }
        }
        for (FieldElement f : type.getEnclosedElements(ElementQuery.ALL_FIELDS.onlyInstance()
            .annotated(a -> a.hasAnnotation(JSON_VALUE)))) {
            if (f.booleanValue(JSON_VALUE).orElse(true)) {
                return f;
            }
        }
        return null;
    }

    private static boolean isBytes(ClassElement type) {
        return type.isArray() && type.getArrayDimensions() == 1 && type.getName().equals("byte");
    }

    static boolean isCustomScalar(GraphQLType type) {
        return type instanceof GraphQLScalarType scalar && !ScalarInfo.isGraphqlSpecifiedScalar(scalar);
    }

    static boolean isUntyped(ClassElement type) {
        return !type.isArray() && (JavaTypes.isUntyped(type) || type.getName().equals(JSON_NODE));
    }

    static boolean isIgnored(Element element) {
        return element.hasAnnotation(JSON_IGNORE) && element.booleanValue(JSON_IGNORE).orElse(true);
    }

    String describe() {
        return GraphQLClientVisitor.describe(method);
    }

    void fail(String message) {
        failed = true;
        context.fail(message, method);
    }

    void warn(String message) {
        context.warn(message, method);
    }

    /**
     * What the client needs at runtime.
     *
     * @param variables        the variable each parameter binds, or an empty string
     * @param defaulted        the variables with a default value
     * @param headerParameters header names bound from parameters, or empty strings
     * @param path             the response keys of the value the method returns
     * @param elements         whether the method returns a publisher of list elements
     * @param changedText      the document with {@code __typename} added, against which the return type is still to be
     *                         checked, or null if nothing is added
     */
    record Result(List<String> variables, List<String> defaulted, List<String> headerParameters, List<String> path, boolean elements,
                  @Nullable String changedText) {
    }

    /**
     * The JSON values that a built-in scalar takes.
     *
     * @param description the values, for messages
     * @param kinds       the kinds of the values
     */
    private record ScalarInput(String description, Set<JsonKind> kinds) {
    }

    /**
     * Why a type does not hold every value of a scalar.
     *
     * @param problem   the problem, for messages
     * @param holdsSome whether it holds some of the values, which is worth a warning only
     */
    private record Misfit(String problem, boolean holdsSome) {
    }

    /**
     * What the client writes a value as.
     *
     * @param type     the type
     * @param nullable whether it may be null
     * @param what     what has the type, for messages
     */
    private record Written(ClassElement type, boolean nullable, String what) {
    }

    private record Variables(List<String> names, List<String> defaulted, List<String> headerParameters) {
    }

    /**
     * The numbers and characters a value of a scalar may be read into.
     */
    private enum OutputKind {
        SMALL, INT, LONG, FLOAT, DOUBLE, CHAR;

        static @Nullable OutputKind of(String name) {
            return switch (name) {
                case "short", "byte", "java.lang.Short", "java.lang.Byte" -> SMALL;
                case "int", "java.lang.Integer", "java.util.OptionalInt" -> INT;
                case "long", "java.lang.Long", "java.math.BigInteger", "java.util.OptionalLong" -> LONG;
                case "float", "java.lang.Float" -> FLOAT;
                case "double", "java.lang.Double", "java.math.BigDecimal", "java.lang.Number", "java.util.OptionalDouble" -> DOUBLE;
                case "char", "java.lang.Character" -> CHAR;
                default -> null;
            };
        }
    }

    /**
     * Bounds the list depth of input types in one pass over the strongly connected components of
     * the graph of input types, which Tarjan's algorithm finds in the order that a component's
     * successors come before it. The input types of a component, which refer to each other, are
     * bounded by all the lists of their fields that lead within it, as no path through them takes
     * a field twice, plus the deepest field that leads out of it: each input type is visited once,
     * whether several fields share it or it refers back to one above it.
     */
    private static final class ListDepths {

        private final Map<String, Integer> index = new HashMap<>();
        private final Map<String, Integer> low = new HashMap<>();
        private final Deque<GraphQLInputObjectType> stack = new ArrayDeque<>();
        private final Set<String> onStack = new HashSet<>();
        private final Map<String, Integer> component = new HashMap<>();
        private final List<Integer> depths = new ArrayList<>();

        int of(GraphQLInputObjectType inputType) {
            if (!index.containsKey(inputType.getName())) {
                visit(inputType);
            }
            return depths.get(component.get(inputType.getName()));
        }

        private void visit(GraphQLInputObjectType inputType) {
            String name = inputType.getName();
            index.put(name, index.size());
            low.put(name, index.get(name));
            stack.push(inputType);
            onStack.add(name);
            for (GraphQLInputObjectField field : inputType.getFieldDefinitions()) {
                if (held(field) instanceof GraphQLInputObjectType nested) {
                    String nestedName = nested.getName();
                    if (!index.containsKey(nestedName)) {
                        visit(nested);
                        low.put(name, Math.min(low.get(name), low.get(nestedName)));
                    } else if (onStack.contains(nestedName)) {
                        low.put(name, Math.min(low.get(name), index.get(nestedName)));
                    }
                }
            }
            if (!low.get(name).equals(index.get(name))) {
                return;
            }
            int id = depths.size();
            List<GraphQLInputObjectType> members = new ArrayList<>();
            GraphQLInputObjectType member;
            do {
                member = stack.pop();
                onStack.remove(member.getName());
                component.put(member.getName(), id);
                members.add(member);
            } while (member != inputType);
            depths.add(depth(members, id));
        }

        /**
         * @return the bound of the input types of a component, whose fields lead within it or to the components before it
         */
        private int depth(List<GraphQLInputObjectType> members, int id) {
            int within = 0;
            int out = 0;
            for (GraphQLInputObjectType member : members) {
                for (GraphQLInputObjectField field : member.getFieldDefinitions()) {
                    int lists = lists(field);
                    Integer target = held(field) instanceof GraphQLInputObjectType nested ? component.get(nested.getName()) : null;
                    if (target == null) {
                        out = Math.max(out, lists);
                    } else if (target == id) {
                        within += lists;
                    } else {
                        out = Math.max(out, lists + depths.get(target));
                    }
                }
            }
            return within + out;
        }

        private static int lists(GraphQLInputObjectField field) {
            int lists = 0;
            GraphQLType type = GraphQLTypeUtil.unwrapNonNull(field.getType());
            while (type instanceof GraphQLList list) {
                lists++;
                type = GraphQLTypeUtil.unwrapNonNull(list.getWrappedType());
            }
            return lists;
        }

        private static GraphQLType held(GraphQLInputObjectField field) {
            GraphQLType type = GraphQLTypeUtil.unwrapNonNull(field.getType());
            while (type instanceof GraphQLList list) {
                type = GraphQLTypeUtil.unwrapNonNull(list.getWrappedType());
            }
            return type;
        }
    }

    /**
     * The properties of an input object that the client writes.
     */
    private static final class WrittenProperties {

        // the JSON names
        private final Set<String> names = new HashSet<>();
        private int withoutName;
        // the names of the properties that are written without a value too, and whether they may have none
        private final Map<String, Boolean> always = new LinkedHashMap<>();
    }
}
