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
import java.util.Set;

/**
 * Checks the return type of a {@code @GraphQLClient} method against the fields selected by its
 * GraphQL operation, including fragments, {@code @skip}, {@code @include}, and {@code @defer}.
 *
 * @since 6.0.0
 */
final class ClientSelectionChecker {

    private static final int MAX_VARIABLES = 10;

    private final ClientOperationChecker parent;
    private final @Nullable GraphQLSchema schema;
    private final OperationDefinition operation;
    private final MethodElement method;
    private final Map<String, FragmentDefinition> fragments;
    private final Set<String> reportedCycles = new HashSet<>();
    private boolean elements;

    ClientSelectionChecker(ClientOperationChecker parent,
                           @Nullable GraphQLSchema schema,
                           OperationDefinition operation,
                           MethodElement method,
                           Map<String, FragmentDefinition> fragments) {
        this.parent = parent;
        this.schema = schema;
        this.operation = operation;
        this.method = method;
        this.fragments = fragments;
    }

    boolean isElements() {
        return elements;
    }

    void checkFragmentCycles() {
        checkFragmentCycles(operation.getSelectionSet(), new LinkedHashSet<>(), new HashSet<>());
    }

    String @Nullable [] checkResult() {
        boolean subscription = operation.getOperation() == OperationDefinition.Operation.SUBSCRIPTION;
        ClassElement type = method.getGenericReturnType();
        boolean nonNull = method.isSuspend() ? JavaTypes.isNonNullType(type) : JavaTypes.isNonNull(method, type);
        boolean multi = false;
        if (JavaTypes.isBlockingFuture(type)) {
            parent.fail("A method of a @GraphQLClient cannot return a Future that is not a CompletionStage. Return a CompletionStage, a"
                + " Publisher, or the value itself");
            return null;
        }
        if (subscription) {
            if (!JavaTypes.isMulti(type)) {
                parent.fail("The operation of " + parent.describe() + " is a subscription, so the method returns a Publisher of the values of its"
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
        boolean returnsVoid = !type.isArray() && ClientOperationChecker.VOID.contains(type.getName());
        if (returnsVoid && subscription) {
            parent.fail("The subscription of " + parent.describe() + " returns a Publisher of the values of its events, not of " + type.getName());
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
        checkOutput(resultType, selected.selections(), type, nonNull, selected.what(), "the return type of " + parent.describe());
        return selected.path();
    }

    private @Nullable Selected select() {
        String explicit = method.stringValue(GraphQLClientVisitor.GRAPHQL_PATH).orElse(null);
        boolean hasPath = method.hasAnnotation(GraphQLClientVisitor.GRAPHQL_PATH);
        List<String> path = new ArrayList<>();
        if (hasPath) {
            String value = explicit == null ? "" : explicit.strip();
            if (!value.isEmpty()) {
                for (String key : value.split("\\.", -1)) {
                    if (!key.matches("[_A-Za-z][_0-9A-Za-z]*")) {
                        parent.fail("The @GraphQLPath " + value + " of " + parent.describe() + " is not a path of response keys separated by dots,"
                            + " such as book.author");
                        return null;
                    }
                    path.add(key);
                }
            }
        }
        GraphQLObjectType root = schema == null ? null : rootType();
        if (schema != null && root == null) {
            parent.fail("The schema of the service has no " + operation.getOperation().name().toLowerCase() + " type for the operation of "
                + parent.describe());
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
        String what = "The data of the operation of " + parent.describe();
        boolean nullable = false;
        List<String> walked = new ArrayList<>();
        for (int i = 0; i < path.size(); i++) {
            String key = path.get(i);
            if (type == null) {
                // without a schema, the keys are only looked up in the document
                if (!syntacticKeys(selections).contains(key)) {
                    parent.fail("The operation of " + parent.describe() + " selects no field " + key + (walked.isEmpty() ? "" : " in "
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
                parent.fail("The path " + String.join(".", path) + " of " + parent.describe() + " goes through the list " + String.join(".", walked)
                    + ". A path selects the fields of objects");
                return null;
            }
            if (!(unwrapped instanceof GraphQLCompositeType composite)) {
                parent.fail("The path " + String.join(".", path) + " of " + parent.describe() + " goes through " + String.join(".", walked)
                    + ", which has no fields");
                return null;
            }
            Map<String, Selection> fields = collect(composite, branches);
            Selection selection = fields.get(key);
            if (selection == null) {
                parent.fail("The operation of " + parent.describe() + " selects no field " + key + (walked.isEmpty() ? "" : " in "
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
            parent.fail(what + " is nullable in the schema, but " + javaWhat + " is the primitive type " + javaType.getName()
                + ", which cannot be null. Use its wrapper type");
            return;
        } else if (javaNonNull) {
            parent.fail(what + " is nullable in the schema, but " + javaWhat + " is declared non-null");
            return;
        }
        if (ClientOperationChecker.isUntyped(javaType) || !javaType.isArray() && JavaTypes.isMap(javaType) && schemaType instanceof GraphQLCompositeType) {
            // the value of an object, as a map of its fields
            return;
        }
        if (schemaType instanceof GraphQLList list) {
            if (!JavaTypes.isCollection(javaType)) {
                parent.fail(what + " is a list in the schema, but " + javaWhat + " is " + javaType.getName() + ", which is not a collection");
                return;
            }
            ClassElement element = JavaTypes.elementType(javaType);
            checkOutput((GraphQLOutputType) list.getWrappedType(), selections, element,
                JavaTypes.isNonNullType(element), what + " element", javaWhat + " element");
            return;
        }
        if (JavaTypes.isCollection(javaType)) {
            parent.fail(what + " is not a list in the schema, but " + javaWhat + " is a collection, " + javaType.getName());
            return;
        }
        if (schemaType instanceof GraphQLScalarType scalar) {
            parent.checkScalarOutput(scalar, javaType, what, javaWhat);
        } else if (schemaType instanceof GraphQLEnumType enumType) {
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
        } else if (schemaType instanceof GraphQLCompositeType composite) {
            checkObject(composite, selections, javaType, what, javaWhat);
        }
    }

    private void checkObject(GraphQLCompositeType schemaType, Selections selections, ClassElement type, String what,
                             String javaWhat) {
        if (!ClientOperationChecker.isBean(type)) {
            parent.fail(what + " is the type " + schemaType.getName() + " in the schema, but " + javaWhat + " is " + type.getName()
                + ", which is not a class with properties");
            return;
        }
        if (type.isInterface() || type.isAbstract()) {
            // a polymorphic type, whose subtypes Micronaut Serialization picks
            return;
        }
        if (!parent.isDeserializable(type)) {
            parent.requireImport(type, what + " has the type " + schemaType.getName() + ", whose values the client reads into "
                + type.getName() + " with Micronaut Serialization, but it is not annotated with @Serdeable");
        }
        Map<String, Selection> selected = collect(schemaType, selections);
        for (Map.Entry<String, Element> property : readProperties(type).entrySet()) {
            String name = property.getKey();
            Element element = property.getValue();
            Selection selection = selected.get(name);
            if (selection == null) {
                parent.fail("The property " + element.getName() + " of " + type.getName() + " is not selected: the operation of " + parent.describe()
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
                // a field of a fragment on another type, or under @skip, @include, or @defer, can be missing
                String missing = fieldWhat + " may be left out of the response, as it is selected under @skip, @include, or @defer, or in a"
                    + " fragment on another type, but " + propertyWhat;
                if (propertyType.isPrimitive() && !propertyType.isArray()) {
                    parent.fail(missing + " is the primitive type " + propertyType.getName() + ", which cannot be null. Use its wrapper type");
                    continue;
                }
                if (nonNull) {
                    parent.fail(missing + " is declared non-null");
                    continue;
                }
                fieldType = (GraphQLOutputType) nonNullType.getWrappedType();
            }
            checkOutput(fieldType, selection.selections(), propertyType, nonNull, fieldWhat, propertyWhat);
        }
    }

    private static Map<String, Element> readProperties(ClassElement type) {
        Map<String, Element> properties = new LinkedHashMap<>();
        Map<String, PropertyElement> beanProperties = new HashMap<>();
        for (PropertyElement property : JavaTypes.beanProperties(type)) {
            beanProperties.put(property.getName(), property);
        }
        type.getPrimaryConstructor().ifPresent(constructor -> {
            for (ParameterElement parameter : constructor.getParameters()) {
                PropertyElement property = beanProperties.get(parameter.getName());
                if (ClientOperationChecker.isIgnored(parameter) || property != null && ClientOperationChecker.isIgnored(property)) {
                    continue;
                }
                String name = ClientOperationChecker.jsonName(parameter,
                    property == null ? parameter.getName() : ClientOperationChecker.jsonName(property, parameter.getName()));
                properties.put(name, parameter);
            }
        });
        for (PropertyElement property : beanProperties.values()) {
            if (property.isReadOnly() || ClientOperationChecker.isIgnored(property)) {
                continue;
            }
            properties.putIfAbsent(ClientOperationChecker.jsonName(property, property.getName()), property);
        }
        return properties;
    }

    private Selections rootSelections() {
        return new Selections(List.of(new Occurrence(operation.getSelectionSet(), Set.of())), 0);
    }

    private Map<String, Selection> collect(GraphQLCompositeType parentType, Selections parents) {
        Map<String, Gathered> gathered = new LinkedHashMap<>();
        for (Occurrence occurrence : parents.occurrences()) {
            gather(parentType, occurrence.selectionSet(), occurrence.conditions(), parents.depth(), gathered, new HashSet<>());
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

    private void gather(GraphQLCompositeType parentType, SelectionSet selectionSet, Set<Condition> conditions, int depth,
                        Map<String, Gathered> fields, Set<String> visited) {
        for (graphql.language.Selection<?> selection : selectionSet.getSelections()) {
            Set<Condition> here = withDirectives(conditions, selection);
            if (selection instanceof Field field) {
                GraphQLOutputType type;
                if (field.getName().equals(Introspection.TypeNameMetaFieldDef.getName())) {
                    type = Introspection.TypeNameMetaFieldDef.getType();
                } else if (field.getName().equals(Introspection.SchemaMetaFieldDef.getName()) && isQueryType(parentType)) {
                    type = Introspection.SchemaMetaFieldDef.getType();
                } else if (field.getName().equals(Introspection.TypeMetaFieldDef.getName()) && isQueryType(parentType)) {
                    type = Introspection.TypeMetaFieldDef.getType();
                } else if (parentType instanceof GraphQLFieldsContainer container) {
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
                GraphQLCompositeType fragmentType = condition == null ? parentType : compositeType(condition.getName(), parentType);
                gather(fragmentType, fragment.getSelectionSet(), withTypeCondition(here, fragmentType, parentType, depth), depth, fields,
                    visited);
            } else if (selection instanceof FragmentSpread spread) {
                FragmentDefinition fragment = fragments.get(spread.getName());
                if (fragment == null || !visited.add(spread.getName())) {
                    continue;
                }
                GraphQLCompositeType fragmentType = compositeType(fragment.getTypeCondition().getName(), parentType);
                gather(fragmentType, fragment.getSelectionSet(), withTypeCondition(here, fragmentType, parentType, depth), depth, fields,
                    visited);
                visited.remove(spread.getName());
            }
        }
    }

    private static Set<Condition> withDirectives(Set<Condition> conditions, graphql.language.Selection<?> selection) {
        Set<Condition> here = conditions;
        if (selection instanceof DirectivesContainer<?> container) {
            for (Directive directive : container.getDirectives()) {
                if ("defer".equals(directive.getName())) {
                    Argument argument = directive.getArgument("if");
                    Value<?> value = argument == null ? null : argument.getValue();
                    if (value instanceof BooleanValue constant && !constant.isValue()) {
                        continue;
                    }
                    here = here == conditions ? new HashSet<>(conditions) : here;
                    // each deferred fragment arrives on its own, so each is a condition of its own: a
                    // fragment deferred in another one is not there when the outer one arrives
                    here.add(new Atom("@defer " + location(selection)));
                    continue;
                }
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
        List<GraphQLObjectType> objects;
        if (parentType instanceof GraphQLObjectType object) {
            objects = List.of(object);
        } else if (parentType instanceof GraphQLInterfaceType anInterface) {
            objects = schema.getImplementations(anInterface);
        } else if (parentType instanceof GraphQLUnionType union) {
            objects = union.getTypes().stream().map(GraphQLObjectType.class::cast).toList();
        } else {
            return false;
        }
        return objects.stream().allMatch(object -> fragmentType instanceof GraphQLObjectType
            ? fragmentType.getName().equals(object.getName())
            : schema.isPossibleType(fragmentType, object));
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

    private record Selected(String[] path, @Nullable GraphQLOutputType type, Selections selections, boolean nullable,
                            String what) {
    }

    private record Selection(String name, GraphQLOutputType type, Selections selections, boolean conditional) {
    }

    private record Selections(List<Occurrence> occurrences, int depth) {
    }

    private record Occurrence(@Nullable SelectionSet selectionSet, Set<Condition> conditions) {
    }

    private sealed interface Condition permits Literal, Atom {
    }

    private record Literal(String variable, boolean value) implements Condition {
    }

    private record Atom(String text) implements Condition {
    }

    private record Gathered(String name, GraphQLOutputType type, List<Occurrence> occurrences) {
    }
}
