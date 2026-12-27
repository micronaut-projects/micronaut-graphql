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
import graphql.introspection.Introspection.DirectiveLocation;
import graphql.language.Argument;
import graphql.language.AstPrinter;
import graphql.language.BooleanValue;
import graphql.language.Directive;
import graphql.language.DirectivesContainer;
import graphql.language.Field;
import graphql.language.FragmentSpread;
import graphql.language.Node;
import graphql.language.SelectionSet;
import graphql.language.SourceLocation;
import graphql.parser.ParserOptions;
import graphql.schema.GraphQLCompositeType;
import graphql.schema.GraphQLDirective;
import graphql.schema.GraphQLList;
import graphql.schema.GraphQLObjectType;
import graphql.schema.GraphQLOutputType;
import graphql.schema.GraphQLSchema;
import graphql.schema.GraphQLTypeUtil;
import io.micronaut.core.annotation.AnnotationValue;
import io.micronaut.graphql.processor.ClientSelectionChecker.Occurrence;
import io.micronaut.graphql.processor.ClientSelectionChecker.Selection;
import io.micronaut.graphql.processor.ClientSelectionChecker.Selections;
import io.micronaut.graphql.processor.ClientSelectionChecker.Spot;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.Element;
import io.micronaut.inject.ast.GenericPlaceholderElement;
import org.jspecify.annotations.Nullable;

import java.lang.annotation.Annotation;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Adds {@code __typename} to an operation where a client reads its value into a type whose
 * {@code @JsonTypeInfo} names that property, and the operation does not always select it. It
 * inserts the field into the text, so that comments and layout stay. A fragment that the document
 * spreads more than once stays as it is too: the field is selected beside the spread, as GraphQL
 * merges the selections of a field. Where a class that shares a selection refuses unknown properties,
 * the field is selected beside it, on the types of object that need it. What is selected again comes
 * after what the document selects, as the fields of a mutation run in the order of their first selection.
 *
 * @since 6.0.0
 */
final class ClientTypenames {

    private static final String TYPENAME = Introspection.TypeNameMetaFieldDef.getName();
    private static final String TYPE_INFO = "com.fasterxml.jackson.annotation.JsonTypeInfo";
    private static final String SUB_TYPES = "com.fasterxml.jackson.annotation.JsonSubTypes";
    private static final String TYPE_NAME = "com.fasterxml.jackson.annotation.JsonTypeName";
    private static final String IGNORE_PROPERTIES = "com.fasterxml.jackson.annotation.JsonIgnoreProperties";
    /**
     * The braces of a document, and what may hold others: block strings, strings and comments.
     */
    private static final Pattern BRACES = Pattern.compile("""
        \"""[^"\\\\]*+(?:(?:\\\\\"""|\\\\|"(?!""))[^"\\\\]*+)*+\"""|"(?:[^"\\\\]++|\\\\.)*+"|#[^\\r\\n]*+|[{}]""");
    private static final Set<String> TEXTS = Set.of("java.lang.String", "java.lang.CharSequence", "io.micronaut.json.tree.JsonNode");
    /**
     * The members that name the class of a value whose {@code __typename} is not that of a subtype.
     */
    private static final List<Map.Entry<String, String>> DEFAULTS = List.of(
        Map.entry(TYPE_INFO, "defaultImpl"),
        Map.entry("io.micronaut.context.annotation.DefaultImplementation", "value"),
        Map.entry("io.micronaut.serde.annotation.Serdeable$Deserializable", "as"),
        Map.entry("tools.jackson.databind.annotation.JsonDeserialize", "as"));

    private final ClientSelectionChecker checker;
    private final ClientOperationChecker parent;
    private final GraphQLSchema schema;
    private final String text;
    private final Map<Read, Value> read = new HashMap<>();
    private final Map<Set<Value>, Needs> needs = new HashMap<>();
    /**
     * By the index in the text, which is behind the brace that opens a selection set, or is that of the one that closes it.
     */
    private final Map<Integer, Set<String>> insertions = new TreeMap<>();

    ClientTypenames(ClientSelectionChecker checker, ClientOperationChecker parent, GraphQLSchema schema, String text) {
        this.checker = checker;
        this.parent = parent;
        this.schema = schema;
        this.text = text;
    }

    /**
     * @param type       the type of the value in the schema
     * @param selections what the operation selects of it
     * @param javaType   the type it is read into
     * @return whether the operation needs the field, which may be an error
     */
    boolean find(GraphQLOutputType type, Selections selections, ClassElement javaType) {
        Value value = read(type, selections, javaType, null);
        List<Need> found = value == null ? List.of() : needs(Set.of(value)).needs();
        // the parser would refuse it, which needs several tokens for each selection set
        if (found.stream().mapToLong(Need::size).sum() > ParserOptions.getDefaultParserOptions().getMaxTokens()) {
            parent.fail(tooLarge(parent.describe()));
            return true;
        }
        found.forEach(this::insert);
        return !insertions.isEmpty();
    }

    /**
     * @return the text of the document with what is added, or null if nothing is
     */
    @Nullable String changedText() {
        if (insertions.isEmpty()) {
            return null;
        }
        StringBuilder result = new StringBuilder();
        int from = 0;
        for (Map.Entry<Integer, Set<String>> insertion : insertions.entrySet()) {
            int index = insertion.getKey();
            boolean last = text.charAt(index) == '}';
            // the other side has a space already, or gets none, as beside the other brace
            boolean spaceBefore = Character.isWhitespace(text.charAt(last ? index - 1 : index)) != last;
            result.append(text, from, index).append(spaceBefore ? " " : "").append(String.join(" ", insertion.getValue()))
                .append(spaceBefore ? "" : " ");
            from = index;
        }
        return result.append(text, from, text.length()).toString();
    }

    private void insert(Need need) {
        if (need.spot().own() && need.object() == null) {
            if (need.typename()) {
                insert(offset(need.spot().selectionSet()) + 1, TYPENAME);
            }
            need.below().forEach(this::insert);
            return;
        }
        Spot own = own(need.spot().outer());
        need.typenames().filter(spot -> notRepeated(spot, own).findAny().isPresent()).findFirst().ifPresent(spot -> {
            SourceLocation location = spot.selectionSet().getSourceLocation();
            parent.fail("The client tells the class of a value by __typename, which the operation of " + parent.describe()
                + " does not select. It cannot be added to the selection at " + location.getLine() + ":" + location.getColumn()
                + ", which is under @" + notRepeated(spot, own).findFirst().orElseThrow().getName()
                + ", and which another spread of its fragment or another type of object"
                + " shares. Select __typename there, or in a fragment for this use alone");
        });
        insert(end(own.selectionSet()), beside(need, own));
    }

    private void insert(int index, String selection) {
        insertions.computeIfAbsent(index, key -> new LinkedHashSet<>()).add(selection);
    }

    static String tooLarge(String method) {
        return "The GraphQL document of " + method + " gets too large with __typename, by which the client tells the class of a value: it is"
            + " selected again for each use of a shared fragment, and for each type of object where a class refuses unknown properties."
            + " Select __typename in the document yourself, or let that class ignore unknown properties";
    }

    /**
     * @param holder the selection set around the need to add to
     * @return the selection of the field again, with only what it needs
     */
    private String beside(Need need, Spot holder) {
        String selection = again(need.spot(), Stream.concat(need.typename() ? Stream.of(TYPENAME) : Stream.empty(),
            need.below().stream().map(below -> beside(below, need.spot()))).distinct().collect(Collectors.joining(" ")));
        if (need.object() != null) {
            // GraphQL merges the selections of a field only if its type is the same in both
            GraphQLCompositeType type = checker.typeOf(need.spot().outer());
            String field = ((Field) need.spot().node()).getName();
            if (!describeType(type, field).equals(describeType((GraphQLCompositeType) schema.getType(need.object()), field))) {
                selection = "... on " + type.getName() + " { " + selection + " }";
            }
            selection = "... on " + need.object() + " { " + selection + " }";
        }
        for (Spot spot = need.spot().outer(); !spot.equals(holder); spot = spot.outer()) {
            selection = again(spot, selection);
        }
        return selection;
    }

    private String describeType(GraphQLCompositeType type, String field) {
        return GraphQLTypeUtil.simplePrint(checker.fieldType(type, field));
    }

    private String again(Spot spot, String selections) {
        if (spot.node() instanceof Field field) {
            return text.substring(offset(field), offset(spot.selectionSet())) + "{ " + selections + " }";
        }
        String type = spot.typeCondition() == null ? "" : "on " + spot.typeCondition().getName() + " ";
        String directives = copied((DirectivesContainer<?>) spot.node());
        String ofFragment = spot.node() instanceof FragmentSpread spread ? copied(checker.fragment(spread)) : "";
        if (!directives.isEmpty() && !ofFragment.isEmpty()) {
            // a directive may be allowed only once in a place, and the spread and its fragment are two
            return "... " + directives + "{ ... " + type + ofFragment + "{ " + selections + " } }";
        }
        String condition = type + directives + ofFragment;
        return condition.isEmpty() ? selections : "... " + condition + "{ " + selections + " }";
    }

    private static String copied(DirectivesContainer<?> node) {
        // the only @defer that is left is one that never defers
        return node.getDirectives().stream().filter(directive -> !directive.getName().equals("defer"))
            .map(directive -> AstPrinter.printAst(directive) + " ").collect(Collectors.joining());
    }

    /**
     * @return the nearest selection set, itself included, that nothing else reads
     */
    private static Spot own(Spot spot) {
        return Stream.iterate(spot, Spot::outer).filter(Spot::own).findFirst().orElseThrow();
    }

    /**
     * GraphQL allows a label of {@code @defer} and {@code @stream} only once, and without one the two parts of a value
     * arrive apart, so what has these directives is not selected again. Nor is a fragment with a directive that the schema
     * does not allow on an inline one: a server may leave the fragment out by it.
     *
     * @return the directives between two selection sets that keep the inner one from being selected again in the outer one
     */
    private Stream<Directive> notRepeated(Spot inner, Spot holder) {
        return Stream.iterate(inner, spot -> !spot.equals(holder), Spot::outer).flatMap(spot -> directives(spot)
            .filter(directive -> switch (directive.getName()) {
                case "stream" -> true;
                case "defer" -> !(directive.getArgument("if") instanceof Argument condition
                    && condition.getValue() instanceof BooleanValue constant && !constant.isValue());
                // a field is selected again with the text of its directives
                default -> spot.isFragment() && !(schema.getDirective(directive.getName()) instanceof GraphQLDirective definition
                    && definition.validLocations().contains(DirectiveLocation.INLINE_FRAGMENT));
            }));
    }

    /**
     * @return the directives of the node of a selection set, and for the spread of a fragment those of the fragment
     */
    private Stream<Directive> directives(Spot spot) {
        Stream<Directive> own = ((DirectivesContainer<?>) spot.node()).getDirectives().stream();
        return spot.node() instanceof FragmentSpread spread
            ? Stream.concat(own, checker.fragment(spread).getDirectives().stream()) : own;
    }

    /**
     * @return the conditions of a selection set, among them the directives around it that only the schema defines, as a
     * server may leave out what has one
     */
    private Set<Object> conditions(Occurrence occurrence) {
        Set<Object> conditions = new HashSet<>(occurrence.conditions());
        Stream.iterate(occurrence.spot(), spot -> spot.outer() != null, Spot::outer).flatMap(this::directives)
            .filter(ClientSelectionChecker::isCustom).map(AstPrinter::printAstCompact).forEach(conditions::add);
        return conditions;
    }

    /**
     * @return the index of a node, whose column counts code points from 1
     */
    private int offset(Node<?> node) {
        SourceLocation location = node.getSourceLocation();
        int start = 0;
        for (int line = 1; line < location.getLine(); line++) {
            start = text.indexOf('\n', start) + 1;
        }
        return text.offsetByCodePoints(start, location.getColumn() - 1);
    }

    /**
     * @return the index of the brace that closes a selection set
     */
    private int end(SelectionSet selectionSet) {
        Matcher token = BRACES.matcher(text);
        token.find(offset(selectionSet));
        for (int depth = 1; depth > 0 && token.find();) {
            depth += switch (token.group()) {
                case "{" -> 1;
                case "}" -> -1;
                default -> 0;
            };
        }
        return token.start();
    }

    /**
     * @param type       the type of a field in the schema
     * @param selections what the operation selects of it
     * @param javaType   the type its value is read into
     * @param property   the property that holds the value, or null if none does
     * @return how it is read, or null if it is a value without fields
     */
    private @Nullable Value read(GraphQLOutputType type, Selections selections, ClassElement javaType, @Nullable Element property) {
        // kapt gives a List<Item> of Kotlin as a List<? extends Item>
        ClassElement valueType = JavaTypes.upperBound(JavaTypes.isNamed(javaType, JavaTypes.OPTIONAL) ? JavaTypes.elementType(javaType) : javaType);
        if (valueType == null) {
            return null;
        }
        return switch (GraphQLTypeUtil.unwrapNonNull(type)) {
            case GraphQLList list when JavaTypes.isCollection(valueType) ->
                read((GraphQLOutputType) list.getWrappedType(), selections, JavaTypes.elementType(valueType), property);
            case GraphQLCompositeType composite when JavaTypes.isMap(valueType) -> {
                ClassElement fieldType = valueType.getTypeArguments("java.util.Map").get("V");
                Value value = new Value(selections, List.of(), fieldType != null && !isText(fieldType));
                if (fieldType != null) {
                    // both mappers take the @JsonTypeInfo of a map for its values
                    ClientSelectionChecker.possibleTypes(schema, composite).forEach(object -> checker.collectOf(object, selections)
                        .forEach((key, field) -> readField(value, object, key, field, fieldType, property)));
                }
                yield value;
            }
            case GraphQLCompositeType composite when ClientOperationChecker.isBean(valueType) ->
                readObject(composite, selections, valueType, property);
            default -> null;
        };
    }

    private void readField(Value holder, GraphQLObjectType object, String key, Selection field, ClassElement javaType,
                           @Nullable Element property) {
        Value value = read(field.type(), field.selections(), javaType, property);
        if (value != null) {
            holder.fields.computeIfAbsent(key, name -> new LinkedHashMap<>())
                .computeIfAbsent(object.getName(), name -> new LinkedHashSet<>()).add(value);
        }
    }

    /**
     * @param values what the same part of the operation is read into
     * @return what its selection sets need: a selection that several types of object share needs it for all of them,
     * unless one is read into a class that refuses it
     */
    private Needs needs(Set<Value> values) {
        Needs known = needs.get(values);
        if (known != null) {
            return known;
        }
        Set<Spot> typenames = values.stream().flatMap(value -> value.typenames.stream()).collect(Collectors.toSet());
        boolean refused = values.stream().anyMatch(value -> value.strict && value.spots.stream().anyMatch(typenames::contains));
        Map<String, Map<String, Set<Value>>> fields = new LinkedHashMap<>();
        values.forEach(value -> value.fields.forEach((key, byObject) -> byObject.forEach((object, read) ->
            fields.computeIfAbsent(key, name -> new LinkedHashMap<>()).computeIfAbsent(object, name -> new LinkedHashSet<>()).addAll(read))));
        Map<Spot, List<Need>> below = new HashMap<>();
        for (Map<String, Set<Value>> byObject : fields.values()) {
            for (Map.Entry<String, Needs> part : parts(byObject).entrySet()) {
                refused |= part.getValue().refused();
                for (Need need : part.getValue().needs()) {
                    boolean condition = part.getKey() != null && byObject.values().stream()
                        .filter(read -> read.stream().anyMatch(value -> value.spots.contains(need.spot()))).count() > 1;
                    Spot holder = Stream.iterate(need.spot().outer(), Spot::outer).filter(spot -> !spot.isFragment()).findFirst().orElseThrow();
                    below.computeIfAbsent(holder, key -> new ArrayList<>())
                        .add(condition ? new Need(need.spot(), part.getKey(), need.typename(), need.below()) : need);
                }
            }
        }
        // what a single class reads and refuses cannot be told apart by a type condition further out
        Needs found = new Needs(values.stream().flatMap(value -> value.spots.stream()).distinct()
            .map(spot -> new Need(spot, null, typenames.contains(spot), below.getOrDefault(spot, List.of())))
            .filter(need -> need.typename() || !need.below().isEmpty()).toList(), refused && values.size() > 1);
        needs.put(values, found);
        return found;
    }

    /**
     * @param byObject what a field is read into, by the type of the object
     * @return what the field needs, by the type of object that it is for, or null for all
     */
    private Map<String, Needs> parts(Map<String, Set<Value>> byObject) {
        Needs shared = needs(byObject.values().stream().flatMap(Set::stream).collect(Collectors.toCollection(LinkedHashSet::new)));
        Map<String, Needs> parts = new LinkedHashMap<>();
        if (shared.refused()) {
            byObject.forEach((object, read) -> parts.put(object, needs(read)));
        }
        if (parts.values().stream().noneMatch(part -> !part.refused() && !part.needs().isEmpty())) {
            parts.clear();
            parts.put(null, shared);
        }
        return parts;
    }

    private Value readObject(GraphQLCompositeType type, Selections selections, ClassElement javaType, @Nullable Element property) {
        // what says how the value is read, the nearest first
        List<Element> sources = Stream.concat(Stream.ofNullable(property),
            JavaTypes.hierarchy(javaType).stream().flatMap(source -> Stream.concat(parent.mixins(source), Stream.of(source)))).toList();
        Element typeInfo = sources.stream().filter(source -> source.hasStereotype(TYPE_INFO)).findFirst().orElse(null);
        boolean byTypename = typeInfo != null && isByTypename(typeInfo, property) && !isPlain(javaType, property);
        // the subtypes of a type may hold the type again
        Read key = new Read(JavaTypes.describe(javaType), byTypename, type.getName(), selections);
        Value known = read.get(key);
        if (known != null) {
            return known;
        }
        List<GraphQLObjectType> objects = ClientSelectionChecker.possibleTypes(schema, type);
        // nothing to add where a value of every possible type has the key without a condition
        boolean selected = objects.stream().map(object -> checker.collectOf(object, selections).get(TYPENAME))
            .allMatch(field -> field != null && field.certain());
        List<Spot> typenames = byTypename && !selected && !checker.isSubscriptionRoot(selections) ? typenameSpots(selections) : List.of();
        Collection<Subtype> subtypes = subtypes(javaType, sources);
        boolean byName = byTypename && typeInfo.stringValue(TYPE_INFO, "use").filter("NAME"::equals).isPresent();
        Set<String> typeNames = objects.stream().map(GraphQLObjectType::getName).collect(Collectors.toSet());
        Map<Subtype, Map<String, Element>> properties = new LinkedHashMap<>();
        subtypes.forEach(subtype -> properties.put(subtype,
            readProperties(subtype.type() == javaType ? javaType : withTypeArguments(subtype.type(), javaType))));
        boolean strict = !byTypename && properties.entrySet().stream()
            .anyMatch(entry -> isStrict(entry.getKey().type()) && !entry.getValue().containsKey(TYPENAME));
        Value value = new Value(selections, typenames, strict);
        for (GraphQLObjectType object : objects) {
            Map<String, Selection> fields = checker.collectOf(object, selections);
            Selection typename = fields.get(TYPENAME);
            // the key may be the alias of a field, whose value is not the name of the type
            boolean byType = byName && (typename == null || typename.name().equals(TYPENAME));
            Predicate<Subtype> reads = byType ? readers(object, subtypes, typeNames) : subtype -> true;
            properties.entrySet().stream().filter(entry -> reads.test(entry.getKey()))
                .forEach(entry -> readFields(value, object, fields, entry.getValue()));
        }
        read.put(key, value);
        return value;
    }

    private void readFields(Value value, GraphQLObjectType object, Map<String, Selection> fields, Map<String, Element> properties) {
        properties.forEach((name, holder) -> {
            Selection field = fields.get(name);
            if (field != null) {
                readField(value, object, name, field, ClientSelectionChecker.propertyType(holder), holder);
            }
        });
    }

    /**
     * @param typeNames the names of the types that the value may have
     * @return which classes read an object of the type: those that are named for it, or else those that are named for no other
     */
    private static Predicate<Subtype> readers(GraphQLObjectType object, Collection<Subtype> subtypes, Set<String> typeNames) {
        Predicate<Subtype> named = subtype -> subtype.isNamed(object.getName());
        return subtypes.stream().anyMatch(named) ? named
            : subtype -> subtype.isDefault() || typeNames.stream().noneMatch(subtype::isNamed);
    }

    /**
     * @return whether {@code @JsonTypeInfo} takes the class of a value from its {@code __typename}
     */
    private static boolean isByTypename(Element typeInfo, @Nullable Element property) {
        String include = typeInfo.stringValue(TYPE_INFO, "include").orElse("");
        return typeInfo.stringValue(TYPE_INFO, "property").filter(TYPENAME::equals).isPresent()
            // the name is the key of the wrapping object
            && !include.equals("WRAPPER_OBJECT")
            // the name is beside the property, where __typename is that of the object that has the property
            && !(include.equals("EXTERNAL_PROPERTY") && typeInfo == property);
    }

    /**
     * Micronaut Serialization reads a concrete class as any other class if it only inherits {@code @JsonTypeInfo}, or is
     * final. Jackson Databind, which may read it if it is on the class path, reads it by the type name.
     */
    private boolean isPlain(ClassElement javaType, @Nullable Element property) {
        return parent.isSerde() && !javaType.isInterface() && !javaType.isAbstract() && !KspSources.isKotlinSealed(javaType)
            && (javaType.isFinal() || (property == null || !property.hasStereotype(TYPE_INFO))
                && Stream.concat(parent.mixins(javaType), Stream.of(javaType)).noneMatch(source -> source.hasDeclaredStereotype(TYPE_INFO)));
    }

    /**
     * @return the classes that a value of the type may be read into, the type included
     */
    private Collection<Subtype> subtypes(ClassElement javaType, List<Element> sources) {
        Map<String, Subtype> subtypes = new LinkedHashMap<>();
        collectSubtypes(sources, subtypes);
        if ((javaType.isInterface() || javaType.isAbstract()) && !javaType.isSealed()) {
            // kapt does not show that a type of Kotlin is sealed, nor which classes it permits
            parent.packageClasses(javaType).forEach(found -> addSubtype(found, List.of(), subtypes));
        }
        subtypes.values().removeIf(subtype -> !subtype.type().isAssignable(javaType.getName()));
        subtypes.computeIfAbsent(javaType.getName(), name -> new Subtype(javaType, new HashSet<>()));
        return subtypes.values();
    }

    /**
     * @return whether a class refuses unknown properties, as Micronaut Serialization takes any
     * {@code @JsonIgnoreProperties} that does not ignore them. What the mapper is configured to refuse is not known
     */
    private boolean isStrict(ClassElement type) {
        return Stream.concat(parent.mixins(type), Stream.of(type)).filter(source -> source.hasAnnotation(IGNORE_PROPERTIES)).findFirst()
            .filter(source -> !source.booleanValue(IGNORE_PROPERTIES, "ignoreUnknown").orElse(false)).isPresent();
    }

    /**
     * @return whether a text, as {@code __typename} is one, can be read into the type
     */
    private static boolean isText(ClassElement type) {
        ClassElement bound = JavaTypes.upperBound(type);
        return bound == null || !bound.isArray() && TEXTS.contains(bound.getName());
    }

    /**
     * @return where to add {@code __typename}: to each selection set of the value that nothing else reads, and beside
     * another one only if none before it is in each response that has it, those that cannot be selected again last
     */
    private List<Spot> typenameSpots(Selections selections) {
        Map<Occurrence, Set<Object>> conditions = new IdentityHashMap<>();
        selections.occurrences().forEach(occurrence -> conditions.put(occurrence, conditions(occurrence)));
        List<Occurrence> chosen = new ArrayList<>();
        selections.occurrences().stream().sorted(Comparator.<Occurrence, Boolean>comparing(occurrence -> !occurrence.spot().own())
                .thenComparing(occurrence -> notRepeated(occurrence.spot(), own(occurrence.spot())).findAny().isPresent())
                .thenComparing(occurrence -> conditions.get(occurrence).size()))
            .filter(occurrence -> occurrence.spot().own()
                || chosen.stream().noneMatch(other -> conditions.get(occurrence).containsAll(conditions.get(other))))
            .forEach(chosen::add);
        return chosen.stream().map(Occurrence::spot).filter(spot -> !selectsTypename(spot.selectionSet())).toList();
    }

    /**
     * @return the properties by the JSON names that each mapper that may read the class gives them, without those
     * whose name is not known: they hold the value of a field that is not known either
     */
    private Map<String, Element> readProperties(ClassElement type) {
        Map<String, Element> properties = new LinkedHashMap<>();
        for (JsonNames names : JsonNames.possible(type, parent.isDatabind())) {
            properties.putAll(ClientSelectionChecker.readProperties(type, names, new HashSet<>()));
        }
        return properties;
    }

    /**
     * @return the subtype with the type arguments of its supertype, as {@code Ok<Item>} for {@code Result<Item>}
     */
    private static ClassElement withTypeArguments(ClassElement subtype, ClassElement supertype) {
        Map<String, ClassElement> typeArguments = new LinkedHashMap<>(subtype.getTypeArguments());
        subtype.getTypeArguments(supertype.getName()).forEach((name, argument) -> {
            ClassElement given = supertype.getTypeArguments().get(name);
            if (given != null && argument instanceof GenericPlaceholderElement variable) {
                typeArguments.replace(variable.getVariableName(), given);
            }
        });
        return typeArguments.isEmpty() ? subtype : subtype.withTypeArguments(typeArguments);
    }

    /**
     * @return whether a selection set selects {@code __typename} itself, without a condition
     */
    private static boolean selectsTypename(SelectionSet selectionSet) {
        return selectionSet.getSelections().stream().anyMatch(selection -> selection instanceof Field field
            && field.getName().equals(TYPENAME) && field.getAlias() == null && field.getDirectives().isEmpty());
    }

    /**
     * Adds the subtypes that annotations name or a sealed type permits, and those of each.
     */
    private void collectSubtypes(List<? extends Element> sources, Map<String, Subtype> subtypes) {
        for (Element source : sources) {
            for (Map.Entry<String, String> member : DEFAULTS) {
                source.stringValue(member.getKey(), member.getValue()).flatMap(parent::classElement)
                    .ifPresent(type -> addSubtype(type, List.of(Subtype.DEFAULT), subtypes));
            }
            for (AnnotationValue<Annotation> entry : source.findAnnotation(SUB_TYPES).map(a -> a.getAnnotations("value")).orElse(List.of())) {
                List<String> names = Stream.concat(entry.stringValue("name").stream(), Stream.of(entry.stringValues("names"))).toList();
                entry.stringValue().flatMap(parent::classElement).ifPresent(type -> addSubtype(type, names, subtypes));
            }
            if (source instanceof ClassElement type && type.isSealed()) {
                type.getPermittedSubclasses().forEach(subtype -> addSubtype(subtype, List.of(), subtypes));
            }
        }
    }

    private void addSubtype(ClassElement type, List<String> names, Map<String, Subtype> subtypes) {
        Subtype subtype = subtypes.get(type.getName());
        if (subtype == null) {
            subtype = new Subtype(type, new HashSet<>());
            subtypes.put(type.getName(), subtype);
            Stream.concat(parent.mixins(type), Stream.of(type)).flatMap(source -> source.stringValue(TYPE_NAME).stream()).forEach(subtype.names()::add);
            collectSubtypes(List.of(type), subtypes);
        }
        names.stream().filter(name -> !name.isEmpty()).forEach(subtype.names()::add);
    }

    /**
     * A class that values are read into.
     *
     * @param type  the class
     * @param names the type names that annotations give it, and {@link #DEFAULT} if it takes values of any other name
     */
    private record Subtype(ClassElement type, Set<String> names) {

        private static final String DEFAULT = "*";

        boolean isDefault() {
            return names.contains(DEFAULT);
        }

        boolean isNamed(String name) {
            return names.contains(name)
                || names.stream().allMatch(DEFAULT::equals) && type.getName().equals(type.getPackageName() + "." + name);
        }
    }

    private record Read(String javaType, boolean byTypename, String type, Selections selections) {
    }

    /**
     * A part of the operation as a class or a map reads it. No record, as others hold it many times over.
     */
    private static final class Value {
        private final List<Spot> spots;
        // those of the selection sets that need __typename
        private final List<Spot> typenames;
        // whether __typename is refused
        private final boolean strict;
        // the values of the fields that are read, by key and by the type of the object
        private final Map<String, Map<String, Set<Value>>> fields = new LinkedHashMap<>();

        Value(Selections selections, List<Spot> typenames, boolean strict) {
            this.spots = selections.occurrences().stream().map(Occurrence::spot).toList();
            this.typenames = typenames;
            this.strict = strict;
        }
    }

    /**
     * @param needs   what the selection sets of values need
     * @param refused whether one of the values cannot be read with it
     */
    private record Needs(List<Need> needs, boolean refused) {
    }

    /**
     * What a selection set of a field needs.
     *
     * @param spot     the selection set
     * @param object   the only type of object that it is added for, or null
     * @param typename whether it needs {@code __typename}
     * @param below    what the selection sets of its fields need
     * @param size     the number of selection sets here and below
     */
    private record Need(Spot spot, @Nullable String object, boolean typename, List<Need> below, long size) {

        Need(Spot spot, @Nullable String object, boolean typename, List<Need> below) {
            // the needs below may be the same for many types of object
            this(spot, object, typename, below, Math.min(Integer.MAX_VALUE, 1 + below.stream().mapToLong(Need::size).sum()));
        }

        Stream<Spot> typenames() {
            return Stream.concat(typename ? Stream.of(spot) : Stream.empty(), below.stream().flatMap(Need::typenames));
        }
    }
}
