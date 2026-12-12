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

import graphql.introspection.Introspection;
import graphql.language.Argument;
import graphql.language.AstPrinter;
import graphql.language.BooleanValue;
import graphql.language.Directive;
import graphql.language.DirectivesContainer;
import graphql.language.Document;
import graphql.language.Field;
import graphql.language.FragmentDefinition;
import graphql.language.FragmentSpread;
import graphql.language.InlineFragment;
import graphql.language.ListType;
import graphql.language.NonNullType;
import graphql.language.OperationDefinition;
import graphql.language.SelectionSet;
import graphql.language.Type;
import graphql.language.TypeName;
import graphql.language.Value;
import graphql.language.VariableDefinition;
import graphql.language.VariableReference;
import graphql.schema.GraphQLCompositeType;
import graphql.schema.GraphQLEnumType;
import graphql.schema.GraphQLEnumValueDefinition;
import graphql.schema.GraphQLFieldDefinition;
import graphql.schema.GraphQLFieldsContainer;
import graphql.schema.GraphQLInputObjectField;
import graphql.schema.GraphQLInputObjectType;
import graphql.schema.GraphQLInputType;
import graphql.schema.GraphQLInterfaceType;
import graphql.schema.GraphQLList;
import graphql.schema.GraphQLNamedType;
import graphql.schema.GraphQLNonNull;
import graphql.schema.GraphQLObjectType;
import graphql.schema.GraphQLOutputType;
import graphql.schema.GraphQLScalarType;
import graphql.schema.GraphQLSchema;
import graphql.schema.GraphQLType;
import graphql.schema.GraphQLTypeUtil;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.ElementQuery;
import io.micronaut.inject.ast.Element;
import io.micronaut.inject.ast.MethodElement;
import io.micronaut.inject.ast.ParameterElement;
import io.micronaut.inject.ast.PrimitiveElement;
import io.micronaut.inject.ast.PropertyElement;
import io.micronaut.inject.visitor.VisitorContext;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Checks a method of a GraphQL client against its operation: its parameters against the
 * variables, and its return type against the fields that the operation selects, as the schema
 * types them. Every mismatch fails the build, reported on the method.
 *
 * <p>A result type is read with Micronaut Serialization, so each property it is built with, a
 * constructor parameter or a writable property, must be selected: one that is not would always
 * be null. A selected field that the type has no property for is left out of the value, as
 * Micronaut Serialization ignores unknown properties. Each readable property of a variable's
 * input type is written, so it must be a field of the input type, which the service would reject
 * otherwise.</p>
 *
 * @since 6.0.0
 */
final class ClientOperationChecker {

    private static final String SERDEABLE = "io.micronaut.serde.annotation.Serdeable";
    private static final String SERIALIZABLE = "io.micronaut.serde.annotation.Serdeable$Serializable";
    private static final String DESERIALIZABLE = "io.micronaut.serde.annotation.Serdeable$Deserializable";
    private static final String JSON_PROPERTY = "com.fasterxml.jackson.annotation.JsonProperty";
    private static final String JSON_IGNORE = "com.fasterxml.jackson.annotation.JsonIgnore";
    private static final int MAX_VARIABLES = 10;
    private static final String JSON_VALUE = "com.fasterxml.jackson.annotation.JsonValue";
    private static final Set<String> BUILT_IN_SCALARS = Set.of("Int", "Float", "String", "Boolean", "ID");
    private static final String JSON_NODE = "io.micronaut.json.tree.JsonNode";
    private static final Set<String> VOID = Set.of("void", "java.lang.Void", "kotlin.Unit");

    private final VisitorContext context;
    private final @Nullable GraphQLSchema schema;
    private final OperationDefinition operation;
    private final MethodElement method;
    private final Map<String, FragmentDefinition> fragments = new HashMap<>();
    private final boolean serde;
    private final Set<String> checkedInputs = new HashSet<>();
    private final Set<String> reportedCycles = new HashSet<>();
    private boolean failed;
    private boolean elements;

    ClientOperationChecker(VisitorContext context, @Nullable GraphQLSchema schema, Document document, OperationDefinition operation,
                           MethodElement method) {
        this.context = context;
        this.schema = schema;
        this.operation = operation;
        this.method = method;
        for (FragmentDefinition fragment : document.getDefinitionsOfType(FragmentDefinition.class)) {
            fragments.put(fragment.getName(), fragment);
        }
        this.serde = context.getClassElement(SERDEABLE).isPresent();
    }

    /**
     * @return what the client needs at runtime, or null if the method does not match its operation
     */
    @Nullable Result check() {
        if (schema == null) {
            // validation, which a document is only given with a schema, rejects fragment cycles
            checkFragmentCycles(operation.getSelectionSet(), new LinkedHashSet<>(), new HashSet<>());
        }
        Variables variables = checkVariables();
        String[] path = checkResult();
        if (failed || variables == null || path == null) {
            return null;
        }
        return new Result(variables.names(), variables.defaulted(), path, elements);
    }

    // ---- variables

    private @Nullable Variables checkVariables() {
        Map<String, VariableDefinition> definitions = new LinkedHashMap<>();
        for (VariableDefinition definition : operation.getVariableDefinitions()) {
            definitions.put(definition.getName(), definition);
        }
        ParameterElement[] parameters = method.getParameters();
        String[] names = new String[parameters.length];
        Map<String, ParameterElement> bound = new HashMap<>();
        for (int i = 0; i < parameters.length; i++) {
            ParameterElement parameter = parameters[i];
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
        return new Variables(names, defaulted.toArray(String[]::new));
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
            } else if ((isBean(type) || type.isEnum() && !type.isArray()) && seen.add(type.getName())
                && (member = jsonValue(type)) != null) {
                javaWhat = "the @JsonValue " + member.getName() + " of " + javaWhat;
                type = member instanceof MethodElement method ? method.getGenericReturnType()
                    : ((io.micronaut.inject.ast.FieldElement) member).getGenericType();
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
                fail(what + " is the enum " + enumType.getName() + " in the schema, but " + javaWhat + " of " + describe() + " is a "
                    + type.getName() + ", which is neither an enum nor a String");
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
        if (!checkedInputs.add(inputType.getName() + "|" + type.getName())) {
            return;
        }
        if (serde && !type.hasStereotype(SERDEABLE) && !type.hasStereotype(SERIALIZABLE)) {
            fail(what + " has the input type " + inputType.getName() + ", whose value " + type.getName() + " the client writes with"
                + " Micronaut Serialization, but it is not annotated with @Serdeable");
            return;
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
            ClassElement propertyType = property.getGenericType();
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

    private static String inputFieldNames(GraphQLInputObjectType type) {
        List<String> names = new ArrayList<>();
        for (GraphQLInputObjectField field : type.getFieldDefinitions()) {
            names.add(field.getName());
        }
        return String.join(", ", names);
    }

    // ---- result

    /**
     * @return the path of the value that the method returns, or null if it does not match
     */
    private String @Nullable [] checkResult() {
        boolean subscription = operation.getOperation() == OperationDefinition.Operation.SUBSCRIPTION;
        ClassElement type = method.getGenericReturnType();
        boolean nonNull = method.isSuspend() ? JavaTypes.isNonNullType(type) : JavaTypes.isNonNull(method, type);
        boolean multi = false;
        if (JavaTypes.isBlockingFuture(type)) {
            fail("A method of a @GraphQLClient cannot return a Future that is not a CompletionStage. Return a CompletionStage, a"
                + " Publisher, or the value itself");
            return null;
        }
        if (subscription) {
            if (!JavaTypes.isMulti(type)) {
                fail("The operation of " + describe() + " is a subscription, so the method returns a Publisher of the values of its"
                    + " events, such as a Flux, not " + type.getName());
                return null;
            }
            type = JavaTypes.elementType(type);
            nonNull = false;
        } else if (JavaTypes.isMulti(type)) {
            multi = true;
            type = JavaTypes.elementType(type);
            nonNull = false;
        } else if (JavaTypes.isSingle(type)) {
            type = GraphQLApiVisitor.unwrapSingle(type);
            // an empty publisher, or a stage completed with null
            nonNull = false;
        }
        boolean returnsVoid = !type.isArray() && VOID.contains(type.getName());
        if (returnsVoid && subscription) {
            fail("The subscription of " + describe() + " returns a Publisher of the values of its events, not of " + type.getName());
            return null;
        }
        boolean response = !type.isArray() && type.getName().equals(GraphQLClientVisitor.GRAPHQL_RESPONSE);
        if (response) {
            type = type.getFirstTypeArgument().orElse(ClassElement.of(Object.class));
            nonNull = false;
        }
        if (!type.isArray() && type.getName().equals(JavaTypes.OPTIONAL)) {
            type = JavaTypes.elementType(type);
            nonNull = false;
        }
        Selected selected = select();
        if (selected == null) {
            return null;
        }
        elements = multi && !response && !returnsVoid && !JavaTypes.isCollection(type)
            && (selected.type() == null || GraphQLTypeUtil.unwrapNonNull(selected.type()) instanceof GraphQLList);
        if (returnsVoid || schema == null || selected.type() == null) {
            return selected.path();
        }
        GraphQLOutputType resultType = selected.type();
        if (selected.nullable()) {
            resultType = (GraphQLOutputType) GraphQLTypeUtil.unwrapNonNull(resultType);
        }
        if (elements) {
            resultType = (GraphQLOutputType) ((GraphQLList) GraphQLTypeUtil.unwrapNonNull(resultType)).getWrappedType();
        }
        checkOutput(resultType, selected.selections(), type, nonNull, selected.what(), "the return type of " + describe());
        return selected.path();
    }

    /**
     * @return the field whose value the method returns, at the path of {@code @GraphQLPath} or
     * else the single root field, or the data
     */
    private @Nullable Selected select() {
        String explicit = method.stringValue(GraphQLClientVisitor.GRAPHQL_PATH).orElse(null);
        boolean hasPath = method.hasAnnotation(GraphQLClientVisitor.GRAPHQL_PATH);
        List<String> path = new ArrayList<>();
        if (hasPath) {
            String value = explicit == null ? "" : explicit.strip();
            if (!value.isEmpty()) {
                for (String key : value.split("\\.", -1)) {
                    if (!key.matches("[_A-Za-z][_0-9A-Za-z]*")) {
                        fail("The @GraphQLPath " + value + " of " + describe() + " is not a path of response keys separated by dots,"
                            + " such as book.author");
                        return null;
                    }
                    path.add(key);
                }
            }
        }
        GraphQLObjectType root = schema == null ? null : rootType();
        if (schema != null && root == null) {
            fail("The schema of the service has no " + operation.getOperation().name().toLowerCase() + " type for the operation of "
                + describe());
            return null;
        }
        if (!hasPath) {
            Set<String> keys = schema == null ? syntacticKeys(operation.getSelectionSet())
                : collect(root, rootSelections()).keySet();
            if (keys.size() == 1) {
                path.add(keys.iterator().next());
            }
        }
        GraphQLOutputType type = root == null ? null : GraphQLNonNull.nonNull(root);
        List<SelectionSet> selections = List.of(operation.getSelectionSet());
        Selections branches = rootSelections();
        String what = "The data of the operation of " + describe();
        boolean nullable = false;
        List<String> walked = new ArrayList<>();
        for (int i = 0; i < path.size(); i++) {
            String key = path.get(i);
            if (type == null) {
                // without a schema, the keys are only looked up in the document
                if (!syntacticKeys(selections).contains(key)) {
                    fail("The operation of " + describe() + " selects no field " + key + (walked.isEmpty() ? "" : " in "
                        + String.join(".", walked)) + " for the path of the value it returns");
                    return null;
                }
                selections = syntacticSelections(selections, key);
                walked.add(key);
                continue;
            }
            if (i > 0 && !GraphQLTypeUtil.isNonNull(type)) {
                nullable = true;
            }
            GraphQLType unwrapped = GraphQLTypeUtil.unwrapNonNull(type);
            if (unwrapped instanceof GraphQLList) {
                fail("The path " + String.join(".", path) + " of " + describe() + " goes through the list " + String.join(".", walked)
                    + ". A path selects the fields of objects");
                return null;
            }
            if (!(unwrapped instanceof GraphQLCompositeType composite)) {
                fail("The path " + String.join(".", path) + " of " + describe() + " goes through " + String.join(".", walked)
                    + ", which has no fields");
                return null;
            }
            Map<String, Selection> fields = collect(composite, branches);
            Selection selection = fields.get(key);
            if (selection == null) {
                fail("The operation of " + describe() + " selects no field " + key + (walked.isEmpty() ? "" : " in "
                    + String.join(".", walked)) + " for the path of the value it returns. It selects " + String.join(", ",
                    fields.keySet()));
                return null;
            }
            nullable = nullable || selection.conditional();
            what = "The field " + composite.getName() + "." + selection.name() + (key.equals(selection.name()) ? "" : " (" + key + ")");
            type = selection.type();
            branches = selection.selections();
            walked.add(key);
        }
        if (!path.isEmpty() && type != null && !GraphQLTypeUtil.isNonNull(type)) {
            nullable = true;
        }
        return new Selected(path.toArray(String[]::new), type, branches, nullable, what);
    }

    private @Nullable GraphQLObjectType rootType() {
        return switch (operation.getOperation()) {
            case QUERY -> schema.getQueryType();
            case MUTATION -> schema.getMutationType();
            case SUBSCRIPTION -> schema.getSubscriptionType();
        };
    }

    private void checkOutput(GraphQLOutputType type, Selections selections, ClassElement declaredType, boolean nonNull,
                             String what, String javaWhat) {
        ClassElement javaType = declaredType;
        boolean javaNonNull = nonNull;
        if (!javaType.isArray() && javaType.getName().equals(JavaTypes.OPTIONAL)) {
            javaType = JavaTypes.elementType(javaType);
            javaNonNull = false;
        }
        GraphQLOutputType schemaType = type;
        if (type instanceof GraphQLNonNull nonNullType) {
            schemaType = (GraphQLOutputType) nonNullType.getWrappedType();
        } else if (javaType.isPrimitive() && !javaType.isArray()) {
            fail(what + " is nullable in the schema, but " + javaWhat + " is the primitive type " + javaType.getName()
                + ", which cannot be null. Use its wrapper type");
            return;
        } else if (javaNonNull) {
            fail(what + " is nullable in the schema, but " + javaWhat + " is declared non-null");
            return;
        }
        if (isUntyped(javaType) || !javaType.isArray() && JavaTypes.isMap(javaType) && schemaType instanceof GraphQLCompositeType) {
            // the value of an object, as a map of its fields
            return;
        }
        if (schemaType instanceof GraphQLList list) {
            if (!JavaTypes.isCollection(javaType)) {
                fail(what + " is a list in the schema, but " + javaWhat + " is " + javaType.getName() + ", which is not a collection");
                return;
            }
            ClassElement element = JavaTypes.elementType(javaType);
            checkOutput((GraphQLOutputType) list.getWrappedType(), selections, element,
                JavaTypes.isNonNullType(element), what + " element", javaWhat + " element");
            return;
        }
        if (JavaTypes.isCollection(javaType)) {
            fail(what + " is not a list in the schema, but " + javaWhat + " is a collection, " + javaType.getName());
            return;
        }
        if (schemaType instanceof GraphQLScalarType scalar) {
            checkScalar(scalar, javaType, what, javaWhat);
        } else if (schemaType instanceof GraphQLEnumType enumType) {
            if (javaType.isEnum()) {
                Set<String> constants = new HashSet<>(enumConstants(javaType));
                for (String value : enumValues(enumType)) {
                    if (!constants.contains(value)) {
                        fail(what + " is the enum " + enumType.getName() + ", whose value " + value + " " + javaType.getName()
                            + " has no constant for");
                    }
                }
            } else if (!javaType.getName().equals("java.lang.String")) {
                fail(what + " is the enum " + enumType.getName() + " in the schema, but " + javaWhat + " is " + javaType.getName()
                    + ", which is neither an enum nor a String");
            }
        } else if (schemaType instanceof GraphQLCompositeType composite) {
            checkObject(composite, selections, javaType, what, javaWhat);
        }
    }

    private void checkObject(GraphQLCompositeType schemaType, Selections selections, ClassElement type, String what,
                             String javaWhat) {
        if (!isBean(type)) {
            fail(what + " is the type " + schemaType.getName() + " in the schema, but " + javaWhat + " is " + type.getName()
                + ", which is not a class with properties");
            return;
        }
        if (type.isInterface() || type.isAbstract()) {
            // a polymorphic type, whose subtypes Micronaut Serialization picks
            return;
        }
        if (serde && !type.hasStereotype(SERDEABLE) && !type.hasStereotype(DESERIALIZABLE)) {
            fail(what + " has the type " + schemaType.getName() + ", whose values the client reads into " + type.getName()
                + " with Micronaut Serialization, but it is not annotated with @Serdeable");
            return;
        }
        Map<String, Selection> selected = collect(schemaType, selections);
        for (Map.Entry<String, Element> property : readProperties(type).entrySet()) {
            String name = property.getKey();
            Element element = property.getValue();
            Selection selection = selected.get(name);
            if (selection == null) {
                fail("The property " + element.getName() + " of " + type.getName() + " is not selected: the operation of " + describe()
                    + " selects no field " + name + " of " + schemaType.getName() + (selected.isEmpty() ? ""
                    : ", only " + String.join(", ", selected.keySet())) + ". Select it, or remove the property");
                continue;
            }
            ClassElement propertyType = element instanceof ParameterElement parameter ? parameter.getGenericType()
                : ((PropertyElement) element).getGenericType();
            boolean nonNull = JavaTypes.isNonNull(element, propertyType);
            GraphQLOutputType fieldType = selection.type();
            String fieldWhat = "The field " + schemaType.getName() + "." + selection.name() + (name.equals(selection.name()) ? ""
                : " (" + name + ")");
            String propertyWhat = "the property " + element.getName() + " of " + type.getSimpleName();
            if (selection.conditional() && fieldType instanceof GraphQLNonNull nonNullType) {
                // a field of a fragment on another type, or under @skip or @include, can be missing
                String missing = fieldWhat + " may be left out of the response, as it is selected under @skip or @include, or in a"
                    + " fragment on another type, but " + propertyWhat;
                if (propertyType.isPrimitive() && !propertyType.isArray()) {
                    fail(missing + " is the primitive type " + propertyType.getName() + ", which cannot be null. Use its wrapper type");
                    continue;
                }
                if (nonNull) {
                    fail(missing + " is declared non-null");
                    continue;
                }
                fieldType = (GraphQLOutputType) nonNullType.getWrappedType();
            }
            checkOutput(fieldType, selection.selections(), propertyType, nonNull, fieldWhat, propertyWhat);
        }
    }

    /**
     * @return the properties that a value of the type is read into, by JSON name: the parameters
     * of its constructor, and its writable properties
     */
    private static Map<String, Element> readProperties(ClassElement type) {
        Map<String, Element> properties = new LinkedHashMap<>();
        Map<String, PropertyElement> beanProperties = new HashMap<>();
        for (PropertyElement property : JavaTypes.beanProperties(type)) {
            beanProperties.put(property.getName(), property);
        }
        type.getPrimaryConstructor().ifPresent(constructor -> {
            for (ParameterElement parameter : constructor.getParameters()) {
                PropertyElement property = beanProperties.get(parameter.getName());
                if (isIgnored(parameter) || property != null && isIgnored(property)) {
                    continue;
                }
                String name = jsonName(parameter, property == null ? parameter.getName() : jsonName(property, parameter.getName()));
                properties.put(name, parameter);
            }
        });
        for (PropertyElement property : beanProperties.values()) {
            if (property.isReadOnly() || isIgnored(property)) {
                continue;
            }
            properties.putIfAbsent(jsonName(property, property.getName()), property);
        }
        return properties;
    }

    private Selections rootSelections() {
        return new Selections(List.of(new Occurrence(operation.getSelectionSet(), Set.<Condition>of())), 0);
    }

    /**
     * The fields that the occurrences of a field select on its type, by response key, each with
     * its own occurrences.
     *
     * <p>Each occurrence of a field carries the conditions on its path from the root of the
     * operation: the {@code @skip} and {@code @include} directives, and the type conditions of
     * fragments that do not cover the type they are on. A field is there whenever its parent is
     * when, for each occurrence of the parent, the conditions of some occurrence of the field
     * hold whenever those of the parent's occurrence do (see {@link #guaranteed}).</p>
     */
    private Map<String, Selection> collect(GraphQLCompositeType parent, Selections parents) {
        Map<String, Gathered> gathered = new LinkedHashMap<>();
        for (Occurrence occurrence : parents.occurrences()) {
            gather(parent, occurrence.selectionSet(), occurrence.conditions(), parents.depth(), gathered, new HashSet<>());
        }
        Map<String, Selection> fields = new LinkedHashMap<>();
        for (Map.Entry<String, Gathered> entry : gathered.entrySet()) {
            Gathered field = entry.getValue();
            boolean guaranteed = parents.occurrences().stream()
                .allMatch(parentOccurrence -> guaranteed(parentOccurrence.conditions(), field.occurrences()));
            List<Occurrence> withSelections = field.occurrences().stream().filter(o -> o.selectionSet() != null).toList();
            fields.put(entry.getKey(), new Selection(field.name(), field.type(), new Selections(withSelections, parents.depth() + 1),
                !guaranteed));
        }
        return fields;
    }

    /**
     * Whether one of the occurrences of a field is in the response whenever the conditions of an
     * occurrence of its parent hold. The {@code @skip} and {@code @include} directives on a
     * variable are a value of the variable, which the check tries in turn, up to
     * {@value #MAX_VARIABLES} variables: beyond them, one occurrence's conditions must be among
     * the parent's. Any other condition holds only if the parent's occurrence has it.
     *
     * @param parent      the conditions of an occurrence of the parent
     * @param occurrences the occurrences of the field
     * @return whether the field is in the response whenever the parent's occurrence is
     */
    private static boolean guaranteed(Set<Condition> parent, List<Occurrence> occurrences) {
        Map<String, Boolean> fixed = new HashMap<>();
        for (Condition condition : parent) {
            if (condition instanceof Literal literal) {
                Boolean previous = fixed.putIfAbsent(literal.variable(), literal.value());
                if (previous != null && previous != literal.value()) {
                    // the parent's occurrence is never in the response
                    return true;
                }
            }
        }
        List<String> free = occurrences.stream()
            .flatMap(occurrence -> occurrence.conditions().stream())
            .filter(Literal.class::isInstance)
            .map(condition -> ((Literal) condition).variable())
            .filter(variable -> !fixed.containsKey(variable))
            .distinct()
            .toList();
        if (free.size() > MAX_VARIABLES) {
            return occurrences.stream().anyMatch(occurrence -> parent.containsAll(occurrence.conditions()));
        }
        for (int assignment = 0; assignment < 1 << free.size(); assignment++) {
            Map<String, Boolean> values = new HashMap<>(fixed);
            for (int i = 0; i < free.size(); i++) {
                values.put(free.get(i), (assignment >> i & 1) == 1);
            }
            if (occurrences.stream().noneMatch(occurrence -> holds(occurrence.conditions(), parent, values))) {
                return false;
            }
        }
        return true;
    }

    private static boolean holds(Set<Condition> conditions, Set<Condition> parent, Map<String, Boolean> values) {
        for (Condition condition : conditions) {
            boolean holds = condition instanceof Literal literal
                ? values.get(literal.variable()) == literal.value()
                : parent.contains(condition);
            if (!holds) {
                return false;
            }
        }
        return true;
    }

    private void gather(GraphQLCompositeType parent, SelectionSet selectionSet, Set<Condition> conditions, int depth,
                        Map<String, Gathered> fields, Set<String> visited) {
        for (graphql.language.Selection<?> selection : selectionSet.getSelections()) {
            Set<Condition> here = withDirectives(conditions, selection);
            if (selection instanceof Field field) {
                GraphQLOutputType type;
                if (field.getName().equals(Introspection.TypeNameMetaFieldDef.getName())) {
                    type = Introspection.TypeNameMetaFieldDef.getType();
                } else if (field.getName().equals(Introspection.SchemaMetaFieldDef.getName()) && isQueryType(parent)) {
                    type = Introspection.SchemaMetaFieldDef.getType();
                } else if (field.getName().equals(Introspection.TypeMetaFieldDef.getName()) && isQueryType(parent)) {
                    type = Introspection.TypeMetaFieldDef.getType();
                } else if (parent instanceof GraphQLFieldsContainer container) {
                    GraphQLFieldDefinition definition = container.getFieldDefinition(field.getName());
                    if (definition == null) {
                        continue;
                    }
                    type = definition.getType();
                } else {
                    continue;
                }
                fields.computeIfAbsent(field.getResultKey(), key -> new Gathered(field.getName(), type, new ArrayList<>()))
                    .occurrences().add(new Occurrence(field.getSelectionSet(), here));
            } else if (selection instanceof InlineFragment fragment) {
                TypeName condition = fragment.getTypeCondition();
                GraphQLCompositeType fragmentType = condition == null ? parent : compositeType(condition.getName(), parent);
                gather(fragmentType, fragment.getSelectionSet(), withTypeCondition(here, fragmentType, parent, depth), depth, fields,
                    visited);
            } else if (selection instanceof FragmentSpread spread) {
                FragmentDefinition fragment = fragments.get(spread.getName());
                if (fragment == null || !visited.add(spread.getName())) {
                    continue;
                }
                GraphQLCompositeType fragmentType = compositeType(fragment.getTypeCondition().getName(), parent);
                gather(fragmentType, fragment.getSelectionSet(), withTypeCondition(here, fragmentType, parent, depth), depth, fields,
                    visited);
                visited.remove(spread.getName());
            }
        }
    }

    /**
     * @return the conditions, with the {@code @skip} and {@code @include} directives of a
     * selection: one on a variable is a value of the variable, one that always holds adds no
     * condition, and any other is a condition of its own
     */
    private static Set<Condition> withDirectives(Set<Condition> conditions, graphql.language.Selection<?> selection) {
        Set<Condition> here = conditions;
        if (selection instanceof DirectivesContainer<?> container) {
            for (Directive directive : container.getDirectives()) {
                boolean include = directive.getName().equals("include");
                if (!include && !directive.getName().equals("skip")) {
                    continue;
                }
                Argument argument = directive.getArgument("if");
                Value<?> value = argument == null ? null : argument.getValue();
                Condition condition;
                if (value instanceof VariableReference variable) {
                    condition = new Literal(variable.getName(), include);
                } else if (value instanceof BooleanValue constant && constant.isValue() == include) {
                    continue;
                } else {
                    condition = new Atom(AstPrinter.printAstCompact(directive));
                }
                here = here == conditions ? new HashSet<>(conditions) : here;
                here.add(condition);
            }
        }
        return here;
    }

    /**
     * @return the conditions, with the type condition of a fragment that does not cover the type
     * it is on, which is the type of the object at a depth of the response
     */
    private static Set<Condition> withTypeCondition(Set<Condition> conditions, GraphQLCompositeType fragmentType,
                                                    GraphQLCompositeType parent, int depth) {
        if (covers(fragmentType, parent)) {
            return conditions;
        }
        Set<Condition> here = new HashSet<>(conditions);
        here.add(new Atom("... on " + fragmentType.getName() + " at " + depth));
        return here;
    }

    private boolean isQueryType(GraphQLCompositeType type) {
        GraphQLObjectType query = schema.getQueryType();
        return query != null && query.getName().equals(type.getName());
    }

    private GraphQLCompositeType compositeType(String name, GraphQLCompositeType fallback) {
        return schema.getType(name) instanceof GraphQLCompositeType composite ? composite : fallback;
    }

    /**
     * @return whether every value of the parent type is of the fragment's type, so that the
     * fragment always applies
     */
    private static boolean covers(GraphQLCompositeType fragmentType, GraphQLCompositeType parent) {
        if (fragmentType.getName().equals(parent.getName())) {
            return true;
        }
        if (parent instanceof GraphQLObjectType object && fragmentType instanceof GraphQLInterfaceType) {
            return object.getInterfaces().stream().anyMatch(type -> ((GraphQLNamedType) type).getName().equals(fragmentType.getName()));
        }
        return false;
    }

    /**
     * @return the response keys that selection sets select, without a schema: those of their
     * fields, and of their fragments
     */
    private Set<String> syntacticKeys(SelectionSet selectionSet) {
        return syntacticKeys(List.of(selectionSet));
    }

    private Set<String> syntacticKeys(List<SelectionSet> selectionSets) {
        Set<String> keys = new LinkedHashSet<>();
        for (SelectionSet selectionSet : selectionSets) {
            syntacticKeys(selectionSet, keys, new LinkedHashSet<>());
        }
        return keys;
    }

    private void syntacticKeys(SelectionSet selectionSet, Set<String> keys, Set<String> active) {
        for (graphql.language.Selection<?> selection : selectionSet.getSelections()) {
            if (selection instanceof Field field) {
                keys.add(field.getResultKey());
            } else if (selection instanceof InlineFragment fragment) {
                syntacticKeys(fragment.getSelectionSet(), keys, active);
            } else if (selection instanceof FragmentSpread spread && fragments.containsKey(spread.getName())) {
                if (enter(spread, active)) {
                    syntacticKeys(fragments.get(spread.getName()).getSelectionSet(), keys, active);
                    active.remove(spread.getName());
                }
            }
        }
    }

    private List<SelectionSet> syntacticSelections(List<SelectionSet> selectionSets, String key) {
        List<SelectionSet> selections = new ArrayList<>();
        for (SelectionSet selectionSet : selectionSets) {
            syntacticSelections(selectionSet, key, selections, new LinkedHashSet<>());
        }
        return selections;
    }

    private void syntacticSelections(SelectionSet selectionSet, String key, List<SelectionSet> selections, Set<String> active) {
        for (graphql.language.Selection<?> selection : selectionSet.getSelections()) {
            if (selection instanceof Field field && field.getResultKey().equals(key) && field.getSelectionSet() != null) {
                selections.add(field.getSelectionSet());
            } else if (selection instanceof InlineFragment fragment) {
                syntacticSelections(fragment.getSelectionSet(), key, selections, active);
            } else if (selection instanceof FragmentSpread spread && fragments.containsKey(spread.getName())) {
                if (enter(spread, active)) {
                    syntacticSelections(fragments.get(spread.getName()).getSelectionSet(), key, selections, active);
                    active.remove(spread.getName());
                }
            }
        }
    }

    /**
     * Walks every selection of the operation, through the fragments it spreads, each once.
     */
    private void checkFragmentCycles(SelectionSet selectionSet, Set<String> active, Set<String> done) {
        for (graphql.language.Selection<?> selection : selectionSet.getSelections()) {
            if (selection instanceof Field field && field.getSelectionSet() != null) {
                checkFragmentCycles(field.getSelectionSet(), active, done);
            } else if (selection instanceof InlineFragment fragment) {
                checkFragmentCycles(fragment.getSelectionSet(), active, done);
            } else if (selection instanceof FragmentSpread spread && fragments.containsKey(spread.getName())
                && !done.contains(spread.getName()) && enter(spread, active)) {
                checkFragmentCycles(fragments.get(spread.getName()).getSelectionSet(), active, done);
                active.remove(spread.getName());
                done.add(spread.getName());
            }
        }
    }

    /**
     * Without a schema the document is not validated, so a fragment may spread itself.
     *
     * @return whether the fragment is not already being walked, which fails the build otherwise
     */
    private boolean enter(FragmentSpread spread, Set<String> active) {
        String name = spread.getName();
        if (active.add(name)) {
            return true;
        }
        if (reportedCycles.add(name)) {
            List<String> cycle = new ArrayList<>(active);
            cycle = cycle.subList(cycle.indexOf(name), cycle.size());
            fail("The fragment " + name + " of the document of " + describe() + " spreads itself, through " + String.join(", ", cycle)
                + ", which GraphQL does not allow");
        }
        return false;
    }

    // ---- types

    private void checkScalar(GraphQLScalarType scalar, ClassElement type, String what, String javaWhat) {
        if (!SchemaValidator.isScalarCompatible(scalar.getName(), type)) {
            fail(what + " has the type " + scalar.getName() + " in the schema, but " + javaWhat + " is " + type.getName()
                + ", which it does not map to");
        }
    }

    /**
     * Checks that the service coerces the JSON value that the client writes for a type to a
     * built-in scalar: a String takes strings, an Int integral numbers within 32 bits, a Float
     * numbers, a Boolean booleans, and an ID strings or integral numbers. A custom scalar takes
     * any value, and a type whose JSON value is not known is checked as a result would be.
     */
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

    /**
     * The kind of JSON value that the client writes for a Java type.
     */
    private enum JsonKind {
        STRING("a JSON string"),
        INT("an integral JSON number within 32 bits"),
        INTEGER("an integral JSON number, which may not fit in 32 bits"),
        NUMBER("a JSON number, which may not be integral"),
        BOOLEAN("a JSON boolean");

        private static final Set<String> STRINGS = Set.of("char", "java.lang.Character", "java.util.UUID");
        private static final Set<String> INTS = Set.of("int", "short", "byte", "java.lang.Integer", "java.lang.Short",
            "java.lang.Byte");
        private static final Set<String> INTEGERS = Set.of("long", "java.lang.Long", "java.math.BigInteger");
        private static final Set<String> NUMBERS = Set.of("float", "double", "java.lang.Float", "java.lang.Double",
            "java.math.BigDecimal", "java.lang.Number");
        private static final Set<String> BOOLEANS = Set.of("boolean", "java.lang.Boolean");

        private final String description;

        JsonKind(String description) {
            this.description = description;
        }

        /**
         * @return the kind of JSON value of a type, or null when it is not known
         */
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

    /**
     * @return the type of the value of an {@code Optional}, {@code OptionalInt},
     * {@code OptionalLong} or {@code OptionalDouble}, which is written as that value, or null when
     * it is empty, or null for another type, an array included
     */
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

    private static Set<String> enumValues(GraphQLEnumType type) {
        Set<String> values = new java.util.LinkedHashSet<>();
        for (GraphQLEnumValueDefinition value : type.getValues()) {
            values.add(value.getName());
        }
        return values;
    }

    private static List<String> enumConstants(ClassElement type) {
        List<String> constants = new ArrayList<>();
        if (type instanceof io.micronaut.inject.ast.EnumElement enumElement) {
            for (io.micronaut.inject.ast.EnumConstantElement constant : enumElement.elements()) {
                constants.add(jsonName(constant, constant.getName()));
            }
        }
        return constants;
    }

    /**
     * @return whether a type is read and written as an object of properties
     */
    private static boolean isBean(ClassElement type) {
        String name = type.getName();
        return !type.isPrimitive() && !type.isEnum() && !type.isArray() && !name.startsWith("java.") && !name.startsWith("kotlin.");
    }

    /**
     * @return the enabled {@code @JsonValue} method or field of a type, whose value it is written
     * as rather than as an object, or null
     */
    private static @Nullable Element jsonValue(ClassElement type) {
        for (MethodElement method : type.getEnclosedElements(ElementQuery.ALL_METHODS.onlyInstance()
            .annotated(a -> a.hasAnnotation(JSON_VALUE)))) {
            if (method.booleanValue(JSON_VALUE).orElse(true) && method.getParameters().length == 0) {
                return method;
            }
        }
        for (io.micronaut.inject.ast.FieldElement field : type.getEnclosedElements(ElementQuery.ALL_FIELDS.onlyInstance()
            .annotated(a -> a.hasAnnotation(JSON_VALUE)))) {
            if (field.booleanValue(JSON_VALUE).orElse(true)) {
                return field;
            }
        }
        return null;
    }

    private static boolean isUntyped(ClassElement type) {
        return !type.isArray() && (JavaTypes.isUntyped(type) || type.getName().equals(JSON_NODE));
    }

    private static boolean isIgnored(Element element) {
        return element.hasAnnotation(JSON_IGNORE) && element.booleanValue(JSON_IGNORE).orElse(true);
    }

    private static String jsonName(Element element, String name) {
        return element.stringValue(JSON_PROPERTY).filter(s -> !s.isEmpty()).orElse(name);
    }

    private String describe() {
        return GraphQLClientVisitor.describe(method);
    }

    private void fail(String message) {
        failed = true;
        context.fail(message, method);
    }

    /**
     * What the client needs at runtime.
     *
     * @param variables the variable each parameter binds, or an empty string
     * @param defaulted the variables with a default value
     * @param path      the response keys of the value the method returns
     * @param elements  whether the method returns a publisher of the elements of a list
     */
    record Result(String[] variables, String[] defaulted, String[] path, boolean elements) {
    }

    private record Variables(String[] names, String[] defaulted) {
    }

    /**
     * The field the method returns the value of.
     *
     * @param path       its path
     * @param type       its type, or null without a schema
     * @param selections its sub-selections
     * @param nullable   whether its value can be null, as the field or one on its path is nullable
     * @param what       the field, for messages
     */
    private record Selected(String[] path, @Nullable GraphQLOutputType type, Selections selections, boolean nullable,
                            String what) {
    }

    /**
     * A field that the occurrences of its parent select.
     *
     * @param name        the name of the field
     * @param type        its type
     * @param selections  its occurrences that have a sub-selection
     * @param conditional whether it may be left out when the parent is there: it is only
     *                    selected in a fragment on another type, or under {@code @skip} or {@code @include}
     */
    private record Selection(String name, GraphQLOutputType type, Selections selections, boolean conditional) {
    }

    /**
     * The occurrences of a field.
     *
     * @param occurrences the occurrences
     * @param depth       the depth in the response of the object they select fields of, the root
     *                    being 0
     */
    private record Selections(List<Occurrence> occurrences, int depth) {
    }

    /**
     * An occurrence of a field.
     *
     * @param selectionSet its sub-selection, or null
     * @param conditions   the conditions on its path from the root of the operation
     */
    private record Occurrence(@Nullable SelectionSet selectionSet, Set<Condition> conditions) {
    }

    /**
     * A condition under which a selection is in the response.
     */
    private sealed interface Condition permits Literal, Atom {
    }

    /**
     * The condition that a variable has a value.
     *
     * @param variable the name of the variable
     * @param value    its value
     */
    private record Literal(String variable, boolean value) implements Condition {
    }

    /**
     * A condition that holds independently of the others: a type condition, or a directive whose
     * argument is not a variable.
     *
     * @param text the condition, written out
     */
    private record Atom(String text) implements Condition {
    }

    /**
     * The occurrences of a field that the occurrences of its parent select.
     *
     * @param name        the name of the field
     * @param type        its type
     * @param occurrences its occurrences
     */
    private record Gathered(String name, GraphQLOutputType type, List<Occurrence> occurrences) {
    }
}
