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
import graphql.language.ListType;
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
import graphql.schema.GraphQLNonNull;
import graphql.schema.GraphQLScalarType;
import graphql.schema.GraphQLSchema;
import graphql.schema.GraphQLType;
import graphql.schema.GraphQLTypeUtil;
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

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Checks a method of a GraphQL client against its operation: its parameters against the
 * variables, its {@code @Header} bindings, and its return type against the selected fields
 * (delegated to {@link ClientSelectionChecker}).
 *
 * @since 6.0.0
 */
final class ClientOperationChecker {

    static final Set<String> VOID = Set.of("void", "java.lang.Void", "kotlin.Unit");

    private static final String SERDEABLE = "io.micronaut.serde.annotation.Serdeable";
    private static final String SERIALIZABLE = "io.micronaut.serde.annotation.Serdeable$Serializable";
    private static final String DESERIALIZABLE = "io.micronaut.serde.annotation.Serdeable$Deserializable";
    private static final String JSON_PROPERTY = "com.fasterxml.jackson.annotation.JsonProperty";
    private static final String JSON_IGNORE = "com.fasterxml.jackson.annotation.JsonIgnore";
    private static final String JSON_VALUE = "com.fasterxml.jackson.annotation.JsonValue";
    private static final Set<String> BUILT_IN_SCALARS = Set.of("Int", "Float", "String", "Boolean", "ID");
    private static final String JSON_NODE = "io.micronaut.json.tree.JsonNode";
    private static final int MAX_GENERIC_DEPTH = 2;

    private final VisitorContext context;
    private final @Nullable GraphQLSchema schema;
    private final OperationDefinition operation;
    private final MethodElement method;
    private final SerdeImports serdeImports;
    private final boolean serde;
    private final Set<String> checkedInputs = new HashSet<>();
    // the type arguments with which each input type is being checked against each generic class
    // on the validation path, as the lengths of their descriptions, innermost last
    private final Map<String, Deque<Integer>> activeInputs = new HashMap<>();
    private final ClientSelectionChecker selectionChecker;
    private boolean failed;

    ClientOperationChecker(VisitorContext context, @Nullable GraphQLSchema schema, Document document, OperationDefinition operation,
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
        this.serde = context.getClassElement(SERDEABLE).isPresent();
        this.selectionChecker = new ClientSelectionChecker(this, schema, operation, method, fragments);
    }

    /**
     * @return what the client needs at runtime, or null if the method does not match its operation
     */
    @Nullable Result check() {
        if (schema == null) {
            selectionChecker.checkFragmentCycles();
        }
        Variables variables = checkVariables();
        String[] path = selectionChecker.checkResult();
        if (failed || variables == null || path == null) {
            return null;
        }
        return new Result(variables.names(), variables.defaulted(), variables.headerParameters(), path, selectionChecker.isElements());
    }

    private @Nullable Variables checkVariables() {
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
            var headerAnnotations = parameter.getAnnotationMetadata().getAnnotationValuesByName(GraphQLClientVisitor.HTTP_HEADER);
            if (!headerAnnotations.isEmpty()) {
                var av = headerAnnotations.get(0);
                String headerName = av.stringValue("name").filter(s -> !s.isBlank())
                    .or(() -> av.stringValue().filter(s -> !s.isBlank()))
                    .orElse(parameter.getName());
                headerParameters[i] = headerName;
                names[i] = "";
                continue;
            }
            headerParameters[i] = "";
            String name = parameter.stringValue(GraphQLClientVisitor.GRAPHQL_VARIABLE).filter(s -> !s.isBlank())
                .map(s -> s.startsWith("$") ? s.substring(1) : s)
                .orElse(parameter.getName());
            VariableDefinition definition = definitions.get(name);
            if (definition == null) {
                fail("The parameter " + parameter.getName() + " of " + describe() + " binds the variable $" + name
                    + ", which the operation does not declare. " + (definitions.isEmpty() ? "The operation has no variables"
                    : "Its variables are $" + String.join(", $", definitions.keySet())) + ". Rename the parameter, or annotate it"
                    + " with @GraphQLVariable");
                continue;
            }
            ParameterElement previous = bound.put(name, parameter);
            if (previous != null) {
                fail("The parameters " + previous.getName() + " and " + parameter.getName() + " of " + describe()
                    + " both bind the variable $" + name);
                continue;
            }
            names[i] = name;
            checkVariable(definition, parameter);
        }
        List<String> defaulted = new ArrayList<>();
        for (VariableDefinition definition : definitions.values()) {
            if (definition.getDefaultValue() != null) {
                defaulted.add(definition.getName());
            }
            if (!bound.containsKey(definition.getName()) && definition.getType() instanceof NonNullType
                && definition.getDefaultValue() == null) {
                fail("The variable $" + definition.getName() + " of the operation of " + describe() + " is required, but no"
                    + " parameter binds it. Add a parameter named " + definition.getName() + ", or annotated with @GraphQLVariable(\""
                    + definition.getName() + "\")");
            }
        }
        for (int i = 0; i < names.length; i++) {
            if (names[i] == null) {
                names[i] = "";
            }
        }
        return new Variables(names, defaulted.toArray(String[]::new), headerParameters);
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
        // a null argument of a variable with a default value is left out, so that the default applies
        boolean defaulted = definition.getDefaultValue() != null;
        if (schema == null) {
            if (definition.getType() instanceof NonNullType && nullable && !defaulted) {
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
        // an optional is written as its value, or null when it is empty, and a type with a
        // @JsonValue member as the value of that member, which may be null
        Set<String> seen = new HashSet<>();
        Element member;
        while (true) {
            ClassElement present = presentType(type);
            if (present != null) {
                type = present;
                nullable = true;
                continue;
            }
            member = (isBean(type) || type.isEnum() && !type.isArray()) && seen.add(type.getName()) ? jsonValue(type) : null;
            if (member != null) {
                javaWhat = "the @JsonValue " + member.getName() + " of " + javaWhat;
                type = member instanceof MethodElement methodElement ? methodElement.getGenericReturnType()
                    : ((FieldElement) member).getGenericType();
                nullable = nullable || JavaTypes.isNullable(member, type);
            } else {
                break;
            }
        }
        if (schemaType instanceof GraphQLNonNull nonNull) {
            if (nullable) {
                fail(what + " is non-null in the schema, but " + javaWhat + " of " + describe() + " is declared nullable");
                return;
            }
            checkInput((GraphQLInputType) nonNull.getWrappedType(), type, false, what, javaWhat);
            return;
        }
        if (isUntyped(type)) {
            return;
        }
        if (schemaType instanceof GraphQLList list) {
            if (!JavaTypes.isCollection(type)) {
                fail(what + " is a list in the schema, but " + javaWhat + " of " + describe() + " is a " + type.getName()
                    + ", which is not a collection");
                return;
            }
            ClassElement element = JavaTypes.elementType(type);
            checkInput((GraphQLInputType) list.getWrappedType(), element, JavaTypes.isNullableType(element), what + " element",
                javaWhat + " element");
            return;
        }
        if (JavaTypes.isCollection(type)) {
            fail(what + " is not a list in the schema, but " + javaWhat + " of " + describe() + " is a collection, "
                + type.getName());
            return;
        }
        if (schemaType instanceof GraphQLScalarType scalar) {
            if (BUILT_IN_SCALARS.contains(scalar.getName()) && isBean(type)) {
                fail(what + " has the type " + scalar.getName() + " in the schema, but " + javaWhat + " of " + describe() + " is "
                    + type.getName() + ", which the client writes as an object. Pass a scalar value, or a type with a @JsonValue");
                return;
            }
            checkScalarInput(scalar, type, what, javaWhat);
        } else if (schemaType instanceof GraphQLEnumType enumType) {
            if (type.isEnum()) {
                Set<String> values = enumValues(enumType);
                for (String constant : enumConstants(type)) {
                    if (!values.contains(constant)) {
                        fail(what + " is the enum " + enumType.getName() + ", which has no value " + constant + " for the constant "
                            + constant + " of " + type.getName());
                    }
                }
            } else if (!type.getName().equals("java.lang.String")) {
                fail(what + " is the enum " + enumType.getName() + " in the schema, but " + javaWhat + " of " + describe()
                    + " is a " + type.getName() + ", which is neither an enum nor a String");
            }
        } else if (schemaType instanceof GraphQLInputObjectType inputType && !JavaTypes.isMap(type)) {
            checkInputObject(inputType, type, what);
        }
    }

    private void checkInputObject(GraphQLInputObjectType inputType, ClassElement type, String what) {
        if (!isBean(type)) {
            fail(what + " is the input type " + inputType.getName() + " in the schema, but " + type.getName()
                + " is not a class with properties");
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
     * for a field whose input type has one
     */
    private static int listDepth(GraphQLInputObjectType inputType) {
        return listDepth(inputType, new HashMap<>(), new HashMap<>()).depth();
    }

    /**
     * @param stack the input types on the path to this one, by their position on it
     * @param done  the depths of the input types whose depth does not depend on the path, as none
     *              of the input types they hold leads back to the path above them: an input type that
     *              several fields share is counted once
     */
    private static ListDepth listDepth(GraphQLInputObjectType inputType, Map<String, Integer> stack, Map<String, Integer> done) {
        String name = inputType.getName();
        Integer known = done.get(name);
        if (known != null) {
            return new ListDepth(known, Integer.MAX_VALUE);
        }
        Integer onPath = stack.get(name);
        if (onPath != null) {
            // a recursive input type: its lists are counted where it first appears
            return new ListDepth(0, onPath);
        }
        int position = stack.size();
        stack.put(name, position);
        int deepest = 0;
        int reaches = Integer.MAX_VALUE;
        for (GraphQLInputObjectField field : inputType.getFieldDefinitions()) {
            int depth = 0;
            GraphQLType type = GraphQLTypeUtil.unwrapNonNull(field.getType());
            while (type instanceof GraphQLList list) {
                depth++;
                type = GraphQLTypeUtil.unwrapNonNull(list.getWrappedType());
            }
            if (type instanceof GraphQLInputObjectType nested) {
                ListDepth held = listDepth(nested, stack, done);
                depth += held.depth();
                reaches = Math.min(reaches, held.reaches());
            }
            deepest = Math.max(deepest, depth);
        }
        stack.remove(name);
        if (reaches >= position) {
            done.put(name, deepest);
            return new ListDepth(deepest, Integer.MAX_VALUE);
        }
        return new ListDepth(deepest, reaches);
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
        Set<String> written = new HashSet<>();
        for (PropertyElement property : JavaTypes.beanProperties(type)) {
            if (property.isWriteOnly() || isIgnored(property)) {
                continue;
            }
            String name = jsonName(property, property.getName());
            written.add(name);
            GraphQLInputObjectField field = inputType.getField(name);
            if (field == null) {
                fail("The property " + property.getName() + " of " + type.getName() + " has no field in the input type "
                    + inputType.getName() + ", which the service rejects. Its fields are " + inputFieldNames(inputType));
                continue;
            }
            ClassElement propertyType = resolved(property.getGenericType(), type);
            boolean nullable = JavaTypes.isNullable(property, propertyType);
            checkInput(field.getType(), propertyType, nullable, "The input field " + inputType.getName() + "." + name,
                "the property " + property.getName() + " of " + type.getSimpleName());
        }
        for (GraphQLInputObjectField field : inputType.getFieldDefinitions()) {
            if (GraphQLTypeUtil.isNonNull(field.getType()) && !field.hasSetDefaultValue() && !written.contains(field.getName())) {
                fail("The input type " + inputType.getName() + " has the required field " + field.getName() + ", which "
                    + type.getName() + " has no property for");
            }
        }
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
        return propertyType.foldBoundGenericTypes(t -> t instanceof GenericPlaceholderElement placeholder
            ? substituted(placeholder, arguments) : t);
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
        if (!SchemaValidator.isScalarCompatible(scalar.getName(), type)) {
            fail(what + " has the type " + scalar.getName() + " in the schema, but " + javaWhat + " is " + type.getName()
                + ", which it does not map to");
        }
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
        String problem = null;
        boolean warning = false;
        switch (scalar.getName()) {
            case "Int" -> {
                if (kind == OutputKind.SMALL) {
                    problem = "which cannot hold every Int, a 32-bit integer. Use int or Integer";
                } else if (kind == OutputKind.FLOAT) {
                    problem = "which holds integers exactly only up to 2^24, so a larger Int is rounded. Use int, long or double";
                    warning = true;
                } else if (kind == OutputKind.DOUBLE) {
                    // a double, as each type of its kind, holds every 32-bit integer exactly
                    return;
                }
            }
            case "Float" -> {
                if (kind == OutputKind.SMALL || kind == OutputKind.INT || kind == OutputKind.LONG) {
                    problem = "which cannot hold a Float with a fraction. Use double, Double or BigDecimal";
                } else if (kind == OutputKind.FLOAT) {
                    problem = "which rounds a Float, a double-precision number. Use double, Double or BigDecimal";
                    warning = true;
                }
            }
            case "ID" -> {
                if (kind == OutputKind.SMALL || kind == OutputKind.INT || kind == OutputKind.FLOAT || kind == OutputKind.DOUBLE) {
                    problem = "which cannot hold every ID: the service writes an ID as a string, which may be any text, or an"
                        + " integer beyond 32 bits. Use String";
                } else if (kind == OutputKind.LONG) {
                    problem = "which reads an ID only when it is an integer: the service writes an ID as a string, which may be"
                        + " any text. Use String";
                    warning = true;
                } else if (kind == OutputKind.CHAR) {
                    problem = "which reads an ID only when it is one character. Use String";
                    warning = true;
                }
            }
            case "String" -> {
                if (kind == OutputKind.CHAR) {
                    problem = "which reads a String only when it is one character. Use String";
                    warning = true;
                } else if (kind != null) {
                    problem = "which reads a String only when it is a number. Use String";
                    warning = true;
                }
            }
            default -> {
            }
        }
        if (problem == null) {
            checkScalar(scalar, type, what, javaWhat);
            return;
        }
        String message = what + " has the type " + scalar.getName() + " in the schema, but " + javaWhat + " is " + type.getName()
            + ", " + problem;
        if (warning) {
            warn(message);
        } else {
            fail(message);
        }
    }

    private void checkScalarInput(GraphQLScalarType scalar, ClassElement type, String what, String javaWhat) {
        JsonKind kind = JsonKind.of(type);
        if (kind == null || !BUILT_IN_SCALARS.contains(scalar.getName())) {
            checkScalar(scalar, type, what, javaWhat);
            return;
        }
        boolean takes = switch (scalar.getName()) {
            case "String" -> kind == JsonKind.STRING;
            case "Int" -> kind == JsonKind.INT;
            case "Float" -> kind == JsonKind.INT || kind == JsonKind.INTEGER || kind == JsonKind.NUMBER;
            case "Boolean" -> kind == JsonKind.BOOLEAN;
            default -> kind == JsonKind.STRING || kind == JsonKind.INT || kind == JsonKind.INTEGER;
        };
        if (!takes) {
            fail(what + " has the type " + scalar.getName() + " in the schema, but " + javaWhat + " of " + describe() + " is "
                + type.getName() + ", which the client writes as " + kind.description + ". " + switch (scalar.getName()) {
                    case "String" -> "A String takes a JSON string";
                    case "Int" -> "An Int takes an integral number within 32 bits";
                    case "Float" -> "A Float takes a JSON number";
                    case "Boolean" -> "A Boolean takes true or false";
                    default -> "An ID takes a JSON string or an integral number";
                });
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
            case JavaTypes.OPTIONAL -> JavaTypes.elementType(type);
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
                constants.add(jsonName(constant, constant.getName()));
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

    static boolean isUntyped(ClassElement type) {
        return !type.isArray() && (JavaTypes.isUntyped(type) || type.getName().equals(JSON_NODE));
    }

    static boolean isIgnored(Element element) {
        return element.hasAnnotation(JSON_IGNORE) && element.booleanValue(JSON_IGNORE).orElse(true);
    }

    static String jsonName(Element element, String name) {
        return element.stringValue(JSON_PROPERTY).filter(s -> !s.isEmpty()).orElse(name);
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
     */
    record Result(String[] variables, String[] defaulted, String[] headerParameters, String[] path, boolean elements) {
    }

    private record Variables(String[] names, String[] defaulted, String[] headerParameters) {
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
     * @param depth   how many lists the deepest list of an input type nests
     * @param reaches the highest position on the path that one of the input types it holds leads
     *                back to, or {@link Integer#MAX_VALUE} if none does
     */
    private record ListDepth(int depth, int reaches) {
    }
}
