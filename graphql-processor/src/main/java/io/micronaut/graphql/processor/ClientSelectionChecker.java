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
import graphql.language.Field;
import graphql.language.FragmentDefinition;
import graphql.language.FragmentSpread;
import graphql.language.InlineFragment;
import graphql.language.Node;
import graphql.language.OperationDefinition;
import graphql.language.SelectionSet;
import graphql.language.SourceLocation;
import graphql.language.TypeName;
import graphql.language.Value;
import graphql.language.VariableReference;
import graphql.schema.GraphQLCompositeType;
import graphql.schema.GraphQLEnumType;
import graphql.schema.GraphQLFieldDefinition;
import graphql.schema.GraphQLFieldsContainer;
import graphql.schema.GraphQLInterfaceType;
import graphql.schema.GraphQLList;
import graphql.schema.GraphQLNonNull;
import graphql.schema.GraphQLObjectType;
import graphql.schema.GraphQLOutputType;
import graphql.schema.GraphQLScalarType;
import graphql.schema.GraphQLSchema;
import graphql.schema.GraphQLType;
import graphql.schema.GraphQLTypeUtil;
import graphql.schema.GraphQLUnionType;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.Element;
import io.micronaut.inject.ast.MethodElement;
import io.micronaut.inject.ast.ParameterElement;
import io.micronaut.inject.ast.PropertyElement;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Checks the return type of a {@code @GraphQLClient} method against the fields selected by its
 * GraphQL operation, including fragments, {@code @skip}, {@code @include}, and {@code @defer}.
 *
 * @since 6.0.0
 */
final class ClientSelectionChecker {

    private static final int MAX_VARIABLES = 10;
    private static final Set<String> KNOWN_DIRECTIVES = Set.of("skip", "include", "defer", "stream");

    private final ClientOperationChecker parent;
    private final @Nullable GraphQLSchema schema;
    private final OperationDefinition operation;
    private final MethodElement method;
    private final Map<String, FragmentDefinition> fragments;
    // the fragments that the document spreads more than once
    private final Set<String> shared;
    private final Set<String> reportedCycles = new HashSet<>();
    private boolean elements;
    // whether what the method gives may lack a deferred field: a value given before the last payload
    // does, and a response may have the error of the field in its place
    private boolean deferredMayBeMissing = true;

    ClientSelectionChecker(ClientOperationChecker parent,
                           @Nullable GraphQLSchema schema,
                           OperationDefinition operation,
                           MethodElement method,
                           Map<String, FragmentDefinition> fragments,
                           Set<String> shared) {
        this.parent = parent;
        this.schema = schema;
        this.operation = operation;
        this.method = method;
        this.fragments = fragments;
        this.shared = shared;
    }

    boolean isElements() {
        return elements;
    }

    /**
     * @return whether the selections are those of the root of a subscription, where GraphQL does not allow {@code __typename}
     */
    boolean isSubscriptionRoot(Selections selections) {
        return selections.depth() == 0 && operation.getOperation() == OperationDefinition.Operation.SUBSCRIPTION;
    }

    void checkFragmentCycles() {
        checkFragmentCycles(operation.getSelectionSet(), new LinkedHashSet<>(), new HashSet<>());
    }

    /**
     * @param typenames finds what to add to the operation, or null if that is done
     * @return the path of the value that the method returns, or null if it cannot return it. If the operation needs an
     * addition, the return type is not checked: that is for the operation with it, whose fields a class may have as properties
     */
    @Nullable List<String> checkResult(@Nullable ClientTypenames typenames) {
        Returned returned = returned();
        if (returned != null) {
            deferredMayBeMissing = returned.deferredMayBeMissing();
        }
        Selected selected = returned == null ? null : select();
        if (selected == null) {
            return null;
        }
        elements = returned.mayGiveElements() && !JavaTypes.isCollection(returned.type())
            && (selected.type() == null || GraphQLTypeUtil.unwrapNonNull(selected.type()) instanceof GraphQLList);
        if (elements) {
            // the client gives the elements that have deferred fields once the last payload has arrived
            deferredMayBeMissing = false;
        }
        if (returned.isVoid() || schema == null || selected.type() == null) {
            return selected.path();
        }
        GraphQLOutputType resultType = selected.type();
        if (selected.nullable()) {
            resultType = (GraphQLOutputType) GraphQLTypeUtil.unwrapNonNull(resultType);
        }
        if (elements) {
            resultType = (GraphQLOutputType) ((GraphQLList) GraphQLTypeUtil.unwrapNonNull(resultType)).getWrappedType();
        }
        if (typenames != null && typenames.find(resultType, selected.selections(), returned.type())) {
            return selected.path();
        }
        checkOutput(resultType, selected.selections(), returned.type(), returned.nonNull(), selected.what(),
            "the return type of " + parent.describe());
        return selected.path();
    }

    /**
     * @return the type of the value that the method returns, or null if it cannot return it that way
     */
    private @Nullable Returned returned() {
        boolean subscription = operation.getOperation() == OperationDefinition.Operation.SUBSCRIPTION;
        ClassElement type = method.getGenericReturnType();
        if (JavaTypes.isBlockingFuture(type)) {
            parent.fail("A method of a @GraphQLClient cannot return a Future that is not a CompletionStage. Return a CompletionStage, a"
                + " Publisher, or the value itself");
            return null;
        }
        boolean multi = JavaTypes.isMulti(type);
        if (subscription && !multi) {
            parent.fail("The operation of " + parent.describe() + " is a subscription, so the method returns a Publisher of the values of its"
                + " events, such as a Flux, not " + type.getName());
            return null;
        }
        // an empty publisher, or a stage completed with null, gives no value
        boolean nonNull = false;
        if (multi) {
            type = JavaTypes.elementType(type);
        } else if (JavaTypes.isSingle(type)) {
            type = GraphQLApiVisitor.unwrapSingle(type);
        } else {
            nonNull = isNonNullValue(type);
        }
        boolean isVoid = !type.isArray() && ClientOperationChecker.VOID.contains(type.getName());
        if (isVoid && subscription) {
            parent.fail("The subscription of " + parent.describe() + " returns a Publisher of the values of its events, not of " + type.getName());
            return null;
        }
        boolean response = JavaTypes.isNamed(type, GraphQLClientVisitor.GRAPHQL_RESPONSE);
        if (response) {
            type = type.getFirstTypeArgument().orElse(ClassElement.of(Object.class));
        }
        boolean optional = JavaTypes.isNamed(type, JavaTypes.OPTIONAL);
        return new Returned(optional ? JavaTypes.elementType(type) : type, nonNull && !response && !optional, isVoid,
            multi && !subscription && !response && !isVoid, multi || response);
    }

    private boolean isNonNullValue(ClassElement type) {
        return method.isSuspend() ? JavaTypes.isNonNullType(type) : JavaTypes.isNonNull(method, type);
    }

    private @Nullable Selected select() {
        boolean hasPath = method.hasAnnotation(GraphQLClientVisitor.GRAPHQL_PATH);
        List<String> path = hasPath ? explicitPath() : List.of();
        if (path == null) {
            return null;
        }
        GraphQLObjectType root = schema == null ? null : rootType();
        if (schema != null && root == null) {
            parent.fail("The schema of the service has no " + operation.getOperation().name().toLowerCase() + " type for the operation of "
                + parent.describe());
            return null;
        }
        if (!hasPath) {
            Set<String> keys = root == null ? syntacticKeys(operation.getSelectionSet())
                : collect(root, rootSelections()).keySet();
            if (keys.size() == 1) {
                path = List.copyOf(keys);
            }
        }
        return root == null ? selectWithoutSchema(path) : select(root, path);
    }

    /**
     * @return the response keys of the {@code @GraphQLPath} of the method, or null if it is not valid
     */
    private @Nullable List<String> explicitPath() {
        String value = method.stringValue(GraphQLClientVisitor.GRAPHQL_PATH).orElse("").strip();
        if (value.isEmpty()) {
            return List.of();
        }
        List<String> path = List.of(value.split("\\.", -1));
        for (String key : path) {
            if (!key.matches("[_A-Za-z][_0-9A-Za-z]*")) {
                parent.fail("The @GraphQLPath " + value + " of " + parent.describe() + " is not a path of response keys separated by dots,"
                    + " such as book.author");
                return null;
            }
        }
        return path;
    }

    /**
     * Without a schema, the keys of the path are only looked up in the document.
     */
    private @Nullable Selected selectWithoutSchema(List<String> path) {
        List<SelectionSet> selections = List.of(operation.getSelectionSet());
        for (int i = 0; i < path.size(); i++) {
            if (!syntacticKeys(selections).contains(path.get(i))) {
                parent.fail(notSelected(path, i));
                return null;
            }
            selections = syntacticSelections(selections, path.get(i));
        }
        return new Selected(path, null, rootSelections(), false, describeData());
    }

    private @Nullable Selected select(GraphQLObjectType root, List<String> path) {
        GraphQLOutputType type = GraphQLNonNull.nonNull(root);
        Selections branches = rootSelections();
        String what = describeData();
        boolean nullable = false;
        for (int i = 0; i < path.size(); i++) {
            String key = path.get(i);
            GraphQLCompositeType composite = compositeType(type, path, i);
            if (composite == null) {
                return null;
            }
            Map<String, Selection> fields = collect(composite, branches);
            Selection selection = fields.get(key);
            if (selection == null) {
                parent.fail(notSelected(path, i) + ". It selects " + String.join(", ", fields.keySet()));
                return null;
            }
            what = describe(composite, key, selection);
            type = selection.type();
            nullable = nullable || selection.conditional() || !GraphQLTypeUtil.isNonNull(type);
            branches = selection.selections();
        }
        return new Selected(path, type, branches, nullable, what);
    }

    /**
     * @return the type whose field the key of a path at an index selects, or null if it has no fields
     */
    private @Nullable GraphQLCompositeType compositeType(GraphQLOutputType type, List<String> path, int index) {
        GraphQLType unwrapped = GraphQLTypeUtil.unwrapNonNull(type);
        if (unwrapped instanceof GraphQLCompositeType composite) {
            return composite;
        }
        String walked = String.join(".", path.subList(0, index));
        parent.fail("The path " + String.join(".", path) + " of " + parent.describe() + " goes through " + (unwrapped instanceof GraphQLList
            ? "the list " + walked + ". A path selects the fields of objects" : walked + ", which has no fields"));
        return null;
    }

    private String notSelected(List<String> path, int index) {
        return "The operation of " + parent.describe() + " selects no field " + path.get(index)
            + (index == 0 ? "" : " in " + String.join(".", path.subList(0, index))) + " for the path of the value it returns";
    }

    private String describeData() {
        return "The data of the operation of " + parent.describe();
    }

    private static String describe(GraphQLCompositeType type, String key, Selection selection) {
        return "The field " + type.getName() + "." + selection.name() + (key.equals(selection.name()) ? "" : " (" + key + ")");
    }

    /**
     * @return the type that the document has a selection set on, which the type of an object may narrow
     */
    GraphQLCompositeType typeOf(Spot spot) {
        if (spot.outer() == null) {
            return Objects.requireNonNull(rootType(), "The operation was checked to have a type");
        }
        GraphQLCompositeType outer = typeOf(spot.outer());
        if (spot.node() instanceof Field field) {
            return (GraphQLCompositeType) GraphQLTypeUtil.unwrapAll(fieldType(outer, field.getName()));
        }
        return spot.typeCondition() == null ? outer : compositeType(spot.typeCondition().getName(), outer);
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
        if (JavaTypes.isNamed(javaType, JavaTypes.OPTIONAL)) {
            javaType = JavaTypes.elementType(javaType);
            javaNonNull = false;
        }
        if (type instanceof GraphQLNonNull nonNullType) {
            checkOutputValue((GraphQLOutputType) nonNullType.getWrappedType(), selections, javaType, what, javaWhat);
        } else if (javaType.isPrimitive() && !javaType.isArray()) {
            parent.fail(what + " is nullable in the schema, but " + javaWhat + " is the primitive type " + javaType.getName()
                + ", which cannot be null. Use its wrapper type");
        } else if (javaNonNull) {
            parent.fail(what + " is nullable in the schema, but " + javaWhat + " is declared non-null");
        } else {
            checkOutputValue(type, selections, javaType, what, javaWhat);
        }
    }

    private void checkOutputValue(GraphQLOutputType schemaType, Selections selections, ClassElement javaType, String what,
                                  String javaWhat) {
        if (ClientOperationChecker.isUntyped(javaType) || !javaType.isArray() && JavaTypes.isMap(javaType) && schemaType instanceof GraphQLCompositeType) {
            // the value of an object, as a map of its fields
            return;
        }
        boolean collection = JavaTypes.isCollection(javaType);
        if (collection && !(schemaType instanceof GraphQLList) && !ClientOperationChecker.isCustomScalar(schemaType)) {
            parent.fail(what + " is not a list in the schema, but " + javaWhat + " is a collection, "
                + (javaType.isArray() ? JavaTypes.describe(javaType) : javaType.getName()));
            return;
        }
        switch (schemaType) {
            case GraphQLList list when collection -> {
                ClassElement element = JavaTypes.elementType(javaType);
                checkOutput((GraphQLOutputType) list.getWrappedType(), selections, element,
                    JavaTypes.isNonNullType(element), what + " element", javaWhat + " element");
            }
            case GraphQLList ignored -> parent.fail(what + " is a list in the schema, but " + javaWhat + " is " + javaType.getName()
                + ", which is not a collection");
            case GraphQLScalarType scalar -> parent.checkScalarOutput(scalar, javaType, what, javaWhat);
            case GraphQLEnumType enumType -> checkEnum(enumType, javaType, what, javaWhat);
            case GraphQLCompositeType composite -> checkObject(composite, selections, javaType, what, javaWhat);
            default -> {
                // a schema has no other output type
            }
        }
    }

    private void checkEnum(GraphQLEnumType enumType, ClassElement javaType, String what, String javaWhat) {
        if (javaType.isEnum()) {
            Set<String> constants = new HashSet<>(ClientOperationChecker.enumConstants(javaType));
            for (String value : ClientOperationChecker.enumValues(enumType)) {
                if (!constants.contains(value)) {
                    parent.fail(what + " is the enum " + enumType.getName() + ", whose value " + value + " " + javaType.getName()
                        + " has no constant for");
                }
            }
        } else if (!javaType.getName().equals("java.lang.String")) {
            parent.fail(what + " is the enum " + enumType.getName() + " in the schema, but " + javaWhat + " is " + javaType.getName()
                + ", which is neither an enum nor a String");
        }
    }

    private void checkObject(GraphQLCompositeType schemaType, Selections selections, ClassElement type, String what,
                             String javaWhat) {
        if (!ClientOperationChecker.isBean(type)) {
            parent.fail(what + " is the type " + schemaType.getName() + " in the schema, but " + javaWhat + " is " + type.getName()
                + ", which is not a class with properties");
            return;
        }
        if (type.isInterface() || type.isAbstract() || KspSources.isKotlinSealed(type)) {
            // a polymorphic type, whose subtypes the JSON mapper picks
            return;
        }
        if (!parent.isDeserializable(type)) {
            parent.requireImport(type, what + " has the type " + schemaType.getName() + ", whose values the client reads into "
                + type.getName() + " with Micronaut Serialization, but it is not annotated with @Serdeable");
        }
        Map<String, Selection> selected = collect(schemaType, selections);
        JsonNames names = JsonNames.read(type, parent.isDatabind());
        Set<String> withoutName = new HashSet<>();
        Map<String, Element> properties = readProperties(type, names, withoutName);
        if (!withoutName.isEmpty()) {
            parent.warnOfNames(type, names, "the selected fields of " + schemaType.getName());
        }
        properties.forEach((name, property) -> {
            Selection selection = selected.get(name);
            if (selection == null) {
                parent.fail("The property " + property.getName() + " of " + type.getName() + " is not selected: the operation of " + parent.describe()
                    + " selects no field " + name + " of " + schemaType.getName() + (selected.isEmpty() ? ""
                    : ", only " + String.join(", ", selected.keySet())) + ". Select it, or remove the property");
            } else {
                checkProperty(selection, describe(schemaType, name, selection), property,
                    "the property " + property.getName() + " of " + type.getSimpleName());
            }
        });
    }

    private void checkProperty(Selection selection, String fieldWhat, Element property, String propertyWhat) {
        ClassElement propertyType = propertyType(property);
        boolean nonNull = JavaTypes.isNonNull(property, propertyType);
        GraphQLOutputType fieldType = selection.type();
        if (selection.conditional() && fieldType instanceof GraphQLNonNull nonNullType) {
            // a field of a fragment on another type, or under @skip, @include, or @defer, can be missing
            String missing = fieldWhat + " may be left out of the response, as it is selected under @skip, @include, or @defer, or in a"
                + " fragment on another type, but " + propertyWhat;
            if (propertyType.isPrimitive() && !propertyType.isArray()) {
                parent.fail(missing + " is the primitive type " + propertyType.getName() + ", which cannot be null. Use its wrapper type");
                return;
            }
            if (nonNull) {
                parent.fail(missing + " is declared non-null");
                return;
            }
            fieldType = (GraphQLOutputType) nonNullType.getWrappedType();
        }
        checkOutput(fieldType, selection.selections(), propertyType, nonNull, fieldWhat, propertyWhat);
    }

    static ClassElement propertyType(Element property) {
        return property instanceof ParameterElement parameter ? parameter.getGenericType()
            : ((PropertyElement) property).getGenericType();
    }

    /**
     * @param type        a class into which the client reads values
     * @param names       the names of its properties
     * @param withoutName is given the names of the properties whose JSON names are not known
     * @return the other properties that are read, by their JSON names
     */
    static Map<String, Element> readProperties(ClassElement type, JsonNames names, Set<String> withoutName) {
        Map<String, Element> properties = new LinkedHashMap<>();
        Map<String, PropertyElement> beanProperties = new HashMap<>();
        for (PropertyElement property : JavaTypes.beanProperties(type)) {
            beanProperties.put(property.getName(), property);
        }
        ParameterElement[] parameters = type.getPrimaryConstructor().map(MethodElement::getParameters)
            .orElse(ParameterElement.ZERO_PARAMETER_ELEMENTS);
        for (ParameterElement parameter : parameters) {
            readParameter(parameter, beanProperties.get(parameter.getName()), names, properties, withoutName);
        }
        for (PropertyElement property : beanProperties.values()) {
            if (property.isReadOnly() || ClientOperationChecker.isIgnored(property)) {
                continue;
            }
            String name = names.of(property, property.getName());
            if (name == null) {
                withoutName.add(property.getName());
            } else {
                properties.putIfAbsent(name, property);
            }
        }
        return properties;
    }

    private static void readParameter(ParameterElement parameter, @Nullable PropertyElement property, JsonNames names,
                                      Map<String, Element> properties, Set<String> withoutName) {
        if (ClientOperationChecker.isIgnored(parameter) || property != null && ClientOperationChecker.isIgnored(property)) {
            return;
        }
        // the annotations of the parameter count before those of the property
        String name = names.of(property == null || JsonNames.explicit(parameter) != null ? parameter : property, parameter.getName());
        if (name == null) {
            withoutName.add(parameter.getName());
        } else {
            properties.put(name, parameter);
        }
    }

    private Selections rootSelections() {
        return new Selections(List.of(new Occurrence(Set.of(), new Spot(null, operation, null, operation.getSelectionSet(), true))), 0);
    }

    private Map<String, Selection> collect(GraphQLCompositeType parentType, Selections parents) {
        return collect(parentType, parents, false);
    }

    /**
     * @return what an object of the type has in the response, without what fragments on other types select
     */
    Map<String, Selection> collectOf(GraphQLObjectType object, Selections parents) {
        return collect(object, parents, true);
    }

    private Map<String, Selection> collect(GraphQLCompositeType parentType, Selections parents, boolean exact) {
        Map<String, Gathered> gathered = new LinkedHashMap<>();
        for (Occurrence occurrence : parents.occurrences()) {
            gather(parentType, occurrence, parents.depth(), gathered, new HashSet<>(), exact);
        }
        Map<String, Selection> fields = new LinkedHashMap<>();
        for (Map.Entry<String, Gathered> entry : gathered.entrySet()) {
            Gathered field = entry.getValue();
            boolean guaranteed = guaranteed(parents, field.occurrences());
            List<Occurrence> plain = field.occurrences().stream().filter(occurrence -> !hasCustomDirective(occurrence.spot())).toList();
            boolean certain = guaranteed && (plain.size() == field.occurrences().size() || guaranteed(parents, plain));
            List<Occurrence> withSelections = field.occurrences().stream().filter(o -> o.spot().selectionSet() != null).toList();
            fields.put(entry.getKey(), new Selection(field.name(), field.type(), new Selections(withSelections, parents.depth() + 1),
                !guaranteed, certain));
        }
        return fields;
    }

    /**
     * @return whether the field, or a fragment around it in its selection set, has a directive that only the schema defines
     */
    private boolean hasCustomDirective(Spot field) {
        return Stream.concat(Stream.of(field), Stream.iterate(field.outer(), Spot::isFragment, Spot::outer))
            .flatMap(spot -> Stream.concat(Stream.of(spot.node()),
                spot.node() instanceof FragmentSpread spread ? Stream.of(fragment(spread)) : Stream.empty()))
            .anyMatch(node -> ((DirectivesContainer<?>) node).getDirectives().stream().anyMatch(ClientSelectionChecker::isCustom));
    }

    /**
     * @return whether a directive is one that only the schema defines, whose meaning is not known here
     */
    static boolean isCustom(Directive directive) {
        return !KNOWN_DIRECTIVES.contains(directive.getName());
    }

    /**
     * @return the fragment of a spread that was followed
     */
    FragmentDefinition fragment(FragmentSpread spread) {
        return fragments.get(spread.getName());
    }

    private static boolean guaranteed(Selections parents, List<Occurrence> occurrences) {
        return parents.occurrences().stream().allMatch(parentOccurrence -> guaranteed(parentOccurrence.conditions(), occurrences));
    }

    private static boolean guaranteed(Set<Condition> parentConditions, List<Occurrence> occurrences) {
        Map<String, Boolean> fixed = new HashMap<>();
        for (Condition condition : parentConditions) {
            if (condition instanceof Literal literal) {
                Boolean previous = fixed.putIfAbsent(literal.variable(), literal.value());
                if (previous != null && previous != literal.value()) {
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
            return occurrences.stream().anyMatch(occurrence -> parentConditions.containsAll(occurrence.conditions()));
        }
        for (int assignment = 0; assignment < 1 << free.size(); assignment++) {
            Map<String, Boolean> values = new HashMap<>(fixed);
            for (int i = 0; i < free.size(); i++) {
                values.put(free.get(i), (assignment >> i & 1) == 1);
            }
            if (occurrences.stream().noneMatch(occurrence -> holds(occurrence.conditions(), parentConditions, values))) {
                return false;
            }
        }
        return true;
    }

    private static boolean holds(Set<Condition> conditions, Set<Condition> parentConditions, Map<String, Boolean> values) {
        for (Condition condition : conditions) {
            boolean holds = condition instanceof Literal literal
                ? values.get(literal.variable()) == literal.value()
                : parentConditions.contains(condition);
            if (!holds) {
                return false;
            }
        }
        return true;
    }

    /**
     * @param exact whether the parent type is that of the object, to which other fragments than those that cover it do not apply
     */
    private void gather(GraphQLCompositeType parentType, Occurrence parentOccurrence, int depth, Map<String, Gathered> fields,
                        Set<String> visited, boolean exact) {
        Spot spot = parentOccurrence.spot();
        for (graphql.language.Selection<?> selection : spot.selectionSet().getSelections()) {
            Set<Condition> here = withDirectives(parentOccurrence.conditions(), selection);
            if (selection instanceof Field field) {
                GraphQLOutputType type = fieldType(parentType, field.getName());
                if (type != null) {
                    fields.computeIfAbsent(field.getResultKey(), key -> new Gathered(field.getName(), type, new ArrayList<>()))
                        .occurrences().add(new Occurrence(here, new Spot(spot, field, null, field.getSelectionSet(), spot.own())));
                }
            } else if (selection instanceof InlineFragment fragment) {
                gatherFragment(parentType, new Occurrence(here, new Spot(spot, fragment, fragment.getTypeCondition(), fragment.getSelectionSet(),
                    spot.own())), depth, fields, visited, exact);
            } else if (selection instanceof FragmentSpread spread && fragments.containsKey(spread.getName())
                && visited.add(spread.getName())) {
                FragmentDefinition fragment = fragments.get(spread.getName());
                gatherFragment(parentType, new Occurrence(here, new Spot(spot, spread, fragment.getTypeCondition(), fragment.getSelectionSet(),
                    spot.own() && !shared.contains(spread.getName()))), depth, fields, visited, exact);
                visited.remove(spread.getName());
            }
        }
    }

    private void gatherFragment(GraphQLCompositeType parentType, Occurrence fragment, int depth, Map<String, Gathered> fields,
                                Set<String> visited, boolean exact) {
        TypeName condition = fragment.spot().typeCondition();
        GraphQLCompositeType fragmentType = condition == null ? parentType : compositeType(condition.getName(), parentType);
        if (!exact) {
            // an object type may narrow the type of a field of its interfaces
            GraphQLCompositeType type = parentType instanceof GraphQLObjectType && covers(fragmentType, parentType) ? parentType : fragmentType;
            gather(type, new Occurrence(withTypeCondition(fragment.conditions(), fragmentType, parentType, depth), fragment.spot()),
                depth, fields, visited, false);
        } else if (covers(fragmentType, parentType)) {
            gather(parentType, fragment, depth, fields, visited, true);
        }
    }

    /**
     * @return the type of a field, one of introspection included, or null if the type has no such field
     */
    @Nullable GraphQLOutputType fieldType(GraphQLCompositeType parentType, String name) {
        if (name.equals(Introspection.TypeNameMetaFieldDef.getName())) {
            return Introspection.TypeNameMetaFieldDef.getType();
        }
        if (name.equals(Introspection.SchemaMetaFieldDef.getName()) && isQueryType(parentType)) {
            return Introspection.SchemaMetaFieldDef.getType();
        }
        if (name.equals(Introspection.TypeMetaFieldDef.getName()) && isQueryType(parentType)) {
            return Introspection.TypeMetaFieldDef.getType();
        }
        GraphQLFieldDefinition definition = parentType instanceof GraphQLFieldsContainer container
            ? container.getFieldDefinition(name) : null;
        return definition == null ? null : definition.getType();
    }

    private Set<Condition> withDirectives(Set<Condition> conditions, graphql.language.Selection<?> selection) {
        if (!(selection instanceof DirectivesContainer<?> container)) {
            return conditions;
        }
        Set<Condition> here = conditions;
        for (Directive directive : container.getDirectives()) {
            Condition condition = condition(directive, selection);
            if (condition != null) {
                here = here == conditions ? new HashSet<>(conditions) : here;
                here.add(condition);
            }
        }
        return here;
    }

    /**
     * @return the condition under which a directive leaves a selection in the response, or null if it always does
     */
    private @Nullable Condition condition(Directive directive, graphql.language.Selection<?> selection) {
        Argument argument = directive.getArgument("if");
        Value<?> value = argument == null ? null : argument.getValue();
        return switch (directive.getName()) {
            case "include" -> condition(directive, value, true);
            case "skip" -> condition(directive, value, false);
            // each deferred fragment arrives on its own, so each is a condition of its own: a
            // fragment deferred in another one is not there when the outer one arrives
            case "defer" -> !deferredMayBeMissing || value instanceof BooleanValue constant && !constant.isValue() ? null
                : new Atom("@defer " + location(selection));
            default -> null;
        };
    }

    private static @Nullable Condition condition(Directive directive, @Nullable Value<?> value, boolean include) {
        if (value instanceof VariableReference variable) {
            return new Literal(variable.getName(), include);
        }
        if (value instanceof BooleanValue constant && constant.isValue() == include) {
            return null;
        }
        return new Atom(AstPrinter.printAstCompact(directive));
    }

    private static String location(graphql.language.Selection<?> selection) {
        SourceLocation location = selection.getSourceLocation();
        return location == null ? "#" + System.identityHashCode(selection)
            : "at " + location.getLine() + ":" + location.getColumn() + (location.getSourceName() == null ? "" : " of " + location.getSourceName());
    }

    private Set<Condition> withTypeCondition(Set<Condition> conditions, GraphQLCompositeType fragmentType,
                                             GraphQLCompositeType parentType, int depth) {
        if (covers(fragmentType, parentType)) {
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
     * @return whether a fragment applies to each object the parent type may be
     */
    private boolean covers(GraphQLCompositeType fragmentType, GraphQLCompositeType parentType) {
        if (fragmentType.getName().equals(parentType.getName())) {
            return true;
        }
        return possibleTypes(schema, parentType).stream().allMatch(object -> fragmentType instanceof GraphQLObjectType
            ? fragmentType.getName().equals(object.getName())
            : schema.isPossibleType(fragmentType, object));
    }

    /**
     * @return the object types that a value of a type may be
     */
    static List<GraphQLObjectType> possibleTypes(GraphQLSchema schema, GraphQLCompositeType type) {
        if (type instanceof GraphQLInterfaceType anInterface) {
            return List.copyOf(schema.getImplementations(anInterface));
        }
        if (type instanceof GraphQLUnionType union) {
            return union.getTypes().stream().map(GraphQLObjectType.class::cast).toList();
        }
        return type instanceof GraphQLObjectType object ? List.of(object) : List.of();
    }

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

    private boolean enter(FragmentSpread spread, Set<String> active) {
        String name = spread.getName();
        if (active.add(name)) {
            return true;
        }
        if (reportedCycles.add(name)) {
            List<String> cycle = new ArrayList<>(active);
            cycle = cycle.subList(cycle.indexOf(name), cycle.size());
            parent.fail("The fragment " + name + " of the document of " + parent.describe() + " spreads itself, through " + String.join(", ", cycle)
                + ", which GraphQL does not allow");
        }
        return false;
    }

    /**
     * What the method returns.
     *
     * @param type                 the type of the value, without the publisher, response or optional that gives it
     * @param nonNull              whether it is declared non-null
     * @param isVoid               whether there is no value
     * @param mayGiveElements      whether a publisher may give the elements of a list
     * @param deferredMayBeMissing whether a value may lack a deferred field, as others follow it or it comes with errors
     */
    private record Returned(ClassElement type, boolean nonNull, boolean isVoid, boolean mayGiveElements,
                            boolean deferredMayBeMissing) {
    }

    private record Selected(List<String> path, @Nullable GraphQLOutputType type, Selections selections, boolean nullable,
                            String what) {
    }

    /**
     * What a response has for a key.
     *
     * @param name        the name of the field
     * @param type        its type
     * @param selections  what is selected of it
     * @param conditional whether a directive of GraphQL or a type condition may leave it out
     * @param certain     whether neither these nor a directive that only the schema defines may leave it out
     */
    record Selection(String name, GraphQLOutputType type, Selections selections, boolean conditional, boolean certain) {
    }

    record Selections(List<Occurrence> occurrences, int depth) {
    }

    record Occurrence(Set<Condition> conditions, Spot spot) {
    }

    /**
     * A selection set on the way from the operation to a field, where each spread of a fragment has its own.
     *
     * @param outer         the selection set that it is selected in, or null for that of the operation
     * @param node          the field, fragment or spread that it belongs to, or the operation
     * @param typeCondition the type condition of the fragment, or null if it has none
     * @param selectionSet  the selection set in the document, or null for a field without one
     * @param own           whether nothing else reads this selection set, as no fragment around it is spread again
     */
    record Spot(@Nullable Spot outer, Node<?> node, @Nullable TypeName typeCondition, @Nullable SelectionSet selectionSet,
                boolean own) {

        boolean isFragment() {
            return outer != null && !(node instanceof Field);
        }
    }

    sealed interface Condition permits Literal, Atom {
    }

    private record Literal(String variable, boolean value) implements Condition {
    }

    private record Atom(String text) implements Condition {
    }

    private record Gathered(String name, GraphQLOutputType type, List<Occurrence> occurrences) {
    }
}
