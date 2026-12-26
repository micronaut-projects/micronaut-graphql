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
import graphql.language.AstPrinter;
import graphql.language.Directive;
import graphql.language.DirectivesContainer;
import graphql.language.Field;
import graphql.language.Node;
import graphql.language.SelectionSet;
import graphql.language.SourceLocation;
import graphql.schema.GraphQLCompositeType;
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
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Adds {@code __typename} to an operation where a client reads its value into a type whose
 * {@code @JsonTypeInfo} names that property, and the operation does not always select it. It
 * inserts the field into the text, so that comments and layout stay. A fragment that the document
 * spreads more than once stays as it is too: the field is selected beside the spread, as GraphQL
 * merges the selections of a field. If only one type of object needs it in a selection that others
 * share, it is selected beside that one, on that type.
 *
 * @since 6.0.0
 */
final class ClientTypenames {

    private static final String TYPENAME = Introspection.TypeNameMetaFieldDef.getName();
    private static final String TYPE_INFO = "com.fasterxml.jackson.annotation.JsonTypeInfo";
    private static final String SUB_TYPES = "com.fasterxml.jackson.annotation.JsonSubTypes";
    private static final String TYPE_NAME = "com.fasterxml.jackson.annotation.JsonTypeName";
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
    private final Map<Read, List<Need>> read = new HashMap<>();
    private final Map<SelectionSet, Set<String>> insertions = new LinkedHashMap<>();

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
        add(type, selections, javaType, null).forEach(this::insert);
        return !insertions.isEmpty();
    }

    /**
     * @return the text of the document with what is added, or null if nothing is
     */
    @Nullable String changedText() {
        if (insertions.isEmpty()) {
            return null;
        }
        Map<Integer, String> texts = new TreeMap<>();
        insertions.forEach((selectionSet, added) -> texts.put(offset(selectionSet) + 1, String.join(" ", added)));
        StringBuilder result = new StringBuilder();
        int from = 0;
        for (Map.Entry<Integer, String> insertion : texts.entrySet()) {
            int start = insertion.getKey();
            boolean spaced = Character.isWhitespace(text.charAt(start));
            result.append(text, from, start).append(spaced ? " " : "").append(insertion.getValue()).append(spaced ? "" : " ");
            from = start;
        }
        return result.append(text, from, text.length()).toString();
    }

    private void insert(Need need) {
        if (need.spot().own() && need.object() == null) {
            if (need.typename()) {
                insert(need.spot(), TYPENAME);
            }
            need.below().forEach(this::insert);
            return;
        }
        if (repeatsIncremental(need, Spot::own)) {
            Need target = need;
            while (!target.typename()) {
                target = target.below().get(0);
            }
            SourceLocation location = target.spot().selectionSet().getSourceLocation();
            parent.fail("The client tells the class of a value by __typename, which the operation of " + parent.describe()
                + " does not select. It cannot be added to the selection at " + location.getLine() + ":" + location.getColumn()
                + ", which is under @defer or @stream, and which another spread of its fragment or another type of object"
                + " shares. Select __typename there, or in a fragment for this use alone");
        }
        Spot own = need.spot().outer();
        while (!own.own()) {
            own = own.outer();
        }
        insert(own, beside(need, Spot::own));
    }

    private void insert(Spot spot, String selection) {
        insertions.computeIfAbsent(spot.selectionSet(), key -> new LinkedHashSet<>()).add(selection);
    }

    /**
     * @param holder whether a selection set around the need is the one to add to
     * @return the selection of the field again, with only what it needs
     */
    private String beside(Need need, Predicate<Spot> holder) {
        String selection = again(need.spot(), selections(need));
        if (need.object() != null) {
            selection = "... on " + need.object() + " { " + selection + " }";
        }
        for (Spot spot = need.spot().outer(); !holder.test(spot); spot = spot.outer()) {
            selection = again(spot, selection);
        }
        return selection;
    }

    private String selections(Need need) {
        return Stream.concat(need.typename() ? Stream.of(TYPENAME) : Stream.empty(),
            need.below().stream().map(below -> beside(below, spot -> !spot.isFragment()))).distinct().collect(Collectors.joining(" "));
    }

    private String again(Spot spot, String selections) {
        if (spot.node() instanceof Field field) {
            return text.substring(offset(field), offset(spot.selectionSet())) + "{ " + selections + " }";
        }
        String condition = (spot.typeCondition() == null ? "" : "on " + spot.typeCondition().getName() + " ")
            + directives(spot).filter(directive -> directive.getName().equals("skip") || directive.getName().equals("include"))
            .map(directive -> AstPrinter.printAst(directive) + " ").collect(Collectors.joining());
        return condition.isEmpty() ? selections : "... " + condition + "{ " + selections + " }";
    }

    /**
     * GraphQL allows a label of {@code @defer} and {@code @stream} only once, and without one the two parts of a value
     * arrive apart, so what has these directives is not selected again.
     */
    private static boolean repeatsIncremental(Need need, Predicate<Spot> holder) {
        return isIncremental(need.spot(), holder) || need.below().stream().anyMatch(below -> repeatsIncremental(below, spot -> !spot.isFragment()));
    }

    private static boolean isIncremental(Spot inner, Predicate<Spot> holder) {
        return Stream.iterate(inner, spot -> spot == inner || !holder.test(spot), Spot::outer).flatMap(ClientTypenames::directives)
            .anyMatch(directive -> directive.getName().equals("defer") || directive.getName().equals("stream"));
    }

    private static Stream<Directive> directives(Spot spot) {
        return ((DirectivesContainer<?>) spot.node()).getDirectives().stream();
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
     * @param type       the type of a field in the schema
     * @param selections what the operation selects of it
     * @param javaType   the type its value is read into
     * @param property   the property that holds the value, or null if none does
     * @return what the selection sets of the value need
     */
    private List<Need> add(GraphQLOutputType type, Selections selections, ClassElement javaType, @Nullable Element property) {
        // kapt gives a List<Item> of Kotlin as a List<? extends Item>
        ClassElement valueType = JavaTypes.upperBound(JavaTypes.isNamed(javaType, JavaTypes.OPTIONAL) ? JavaTypes.elementType(javaType) : javaType);
        if (valueType == null) {
            return List.of();
        }
        return switch (GraphQLTypeUtil.unwrapNonNull(type)) {
            case GraphQLList list when JavaTypes.isCollection(valueType) ->
                add((GraphQLOutputType) list.getWrappedType(), selections, JavaTypes.elementType(valueType), property);
            case GraphQLCompositeType composite when JavaTypes.isMap(valueType) -> {
                ClassElement fieldType = valueType.getTypeArguments("java.util.Map").get("V");
                Map<Spot, Map<String, Need>> needs = new LinkedHashMap<>();
                if (fieldType != null) {
                    // both mappers take the @JsonTypeInfo of a map for its values
                    ClientSelectionChecker.possibleTypes(schema, composite).forEach(object -> checker.collectOf(object, selections).values()
                        .forEach(field -> addField(object, field, fieldType, property, needs)));
                }
                yield needs(selections, List.of(), needs);
            }
            case GraphQLCompositeType composite when ClientOperationChecker.isBean(valueType) ->
                addObject(composite, selections, valueType, property);
            // a value without fields
            default -> List.of();
        };
    }

    /**
     * @param needs is given what an object of the type needs in each selection set of the field, though it may be nothing
     */
    private void addField(GraphQLObjectType object, Selection field, ClassElement javaType, @Nullable Element property,
                          Map<Spot, Map<String, Need>> needs) {
        List<Need> found = add(field.type(), field.selections(), javaType, property);
        for (Occurrence occurrence : field.selections().occurrences()) {
            Spot spot = occurrence.spot();
            Need need = found.stream().filter(each -> each.spot().equals(spot)).findFirst().orElse(new Need(spot, null, false, List.of()));
            // several classes may read the field
            needs.computeIfAbsent(spot, key -> new LinkedHashMap<>()).merge(object.getName(), need, (one, other) -> new Need(spot, null,
                one.typename() || other.typename(), Stream.concat(one.below().stream(), other.below().stream()).distinct().toList()));
        }
    }

    /**
     * @param typenames the selection sets of the value to add {@code __typename} to
     * @param needs     what each type of object needs in the selection sets of the fields that are read
     * @return what each selection set of the value needs, on one type of object only where the types differ
     */
    private List<Need> needs(Selections selections, List<Spot> typenames, Map<Spot, Map<String, Need>> needs) {
        Map<Spot, List<Need>> below = new HashMap<>();
        needs.forEach((spot, byObject) -> {
            Spot holder = spot.outer();
            while (holder.isFragment()) {
                holder = holder.outer();
            }
            List<Need> held = below.computeIfAbsent(holder, key -> new ArrayList<>());
            if (byObject.values().stream().map(this::selections).distinct().count() == 1) {
                byObject.values().stream().limit(1).filter(Need::isNeeded).forEach(held::add);
            } else {
                byObject.forEach((object, need) -> Stream.of(need).filter(Need::isNeeded)
                    .forEach(each -> held.add(new Need(spot, object, each.typename(), each.below()))));
            }
        });
        return selections.occurrences().stream().map(Occurrence::spot)
            .map(spot -> new Need(spot, null, typenames.contains(spot), below.getOrDefault(spot, List.of()))).filter(Need::isNeeded).toList();
    }

    private List<Need> addObject(GraphQLCompositeType type, Selections selections, ClassElement javaType, @Nullable Element property) {
        // what says how the value is read, the nearest first
        List<Element> sources = Stream.concat(Stream.ofNullable(property),
            JavaTypes.hierarchy(javaType).stream().flatMap(source -> Stream.concat(parent.mixins(source), Stream.of(source)))).toList();
        Element typeInfo = sources.stream().filter(source -> source.hasStereotype(TYPE_INFO)).findFirst().orElse(null);
        // Micronaut Serialization reads a concrete class as any other class if it only inherits @JsonTypeInfo, or is
        // final. Jackson Databind, which may read it if it is on the class path, reads it by the type name
        boolean plain = parent.isSerde() && !javaType.isInterface() && !javaType.isAbstract() && !KspSources.isKotlinSealed(javaType)
            && (javaType.isFinal() || (property == null || !property.hasStereotype(TYPE_INFO))
                && Stream.concat(parent.mixins(javaType), Stream.of(javaType)).noneMatch(source -> source.hasDeclaredStereotype(TYPE_INFO)));
        String include = typeInfo == null ? "" : typeInfo.stringValue(TYPE_INFO, "include").orElse("");
        boolean byTypename = !plain && typeInfo != null && typeInfo.stringValue(TYPE_INFO, "property").filter(TYPENAME::equals).isPresent()
            // the name is the key of the wrapping object
            && !include.equals("WRAPPER_OBJECT")
            // the name is beside the property, where __typename is that of the object that has the property
            && !(include.equals("EXTERNAL_PROPERTY") && typeInfo == property);
        // the subtypes of a type may hold the type again
        Read key = new Read(JavaTypes.describe(javaType), byTypename, type.getName(), selections);
        List<Need> known = read.get(key);
        if (known != null) {
            return known;
        }
        List<GraphQLObjectType> objects = ClientSelectionChecker.possibleTypes(schema, type);
        // nothing to add where a value of every possible type has the key without a condition
        boolean selected = objects.stream().map(object -> checker.collectOf(object, selections).get(TYPENAME))
            .allMatch(field -> field != null && !field.conditional());
        List<Spot> typenames = byTypename && !selected && !checker.isSubscriptionRoot(selections) ? typenameSpots(selections) : List.of();
        Map<String, Subtype> subtypes = new LinkedHashMap<>();
        collectSubtypes(sources, subtypes);
        if ((javaType.isInterface() || javaType.isAbstract()) && !javaType.isSealed()) {
            // kapt does not show that a type of Kotlin is sealed, nor which classes it permits
            parent.packageClasses(javaType).forEach(found -> addSubtype(found, List.of(), subtypes));
        }
        subtypes.values().removeIf(subtype -> !subtype.type().isAssignable(javaType.getName()));
        subtypes.computeIfAbsent(javaType.getName(), name -> new Subtype(javaType, new HashSet<>()));
        boolean byName = byTypename && typeInfo.stringValue(TYPE_INFO, "use").filter("NAME"::equals).isPresent();
        Set<String> typeNames = objects.stream().map(GraphQLObjectType::getName).collect(Collectors.toSet());
        Map<Subtype, Map<String, Element>> properties = new LinkedHashMap<>();
        subtypes.values().forEach(subtype -> properties.put(subtype,
            readProperties(subtype.type() == javaType ? javaType : withTypeArguments(subtype.type(), javaType))));
        Map<Spot, Map<String, Need>> needs = new LinkedHashMap<>();
        for (GraphQLObjectType object : objects) {
            Map<String, Selection> fields = checker.collectOf(object, selections);
            Selection typename = fields.get(TYPENAME);
            // the key may be the alias of a field, whose value is not the name of the type
            boolean byType = byName && (typename == null || typename.name().equals(TYPENAME));
            boolean named = byType && subtypes.values().stream().anyMatch(subtype -> subtype.isNamed(object.getName()));
            properties.forEach((subtype, read) -> {
                // the classes that are named for the type read it, or else those that are named for no other
                if (!byType || (named ? subtype.isNamed(object.getName()) : subtype.isDefault() || typeNames.stream().noneMatch(subtype::isNamed))) {
                    read.forEach((name, holder) -> {
                        Selection field = fields.get(name);
                        if (field != null) {
                            addField(object, field, ClientSelectionChecker.propertyType(holder), holder, needs);
                        }
                    });
                }
            });
        }
        List<Need> found = needs(selections, typenames, needs);
        read.put(key, found);
        return found;
    }

    /**
     * @return where to add {@code __typename}: to each selection set of the value that nothing else reads, and beside
     * another one only if none before it is in each response that has it, those that cannot be selected again last
     */
    private static List<Spot> typenameSpots(Selections selections) {
        List<Occurrence> chosen = new ArrayList<>();
        selections.occurrences().stream().sorted(Comparator.<Occurrence, Boolean>comparing(occurrence -> !occurrence.spot().own())
                .thenComparing(occurrence -> !occurrence.spot().own() && isIncremental(occurrence.spot(), Spot::own))
                .thenComparing(occurrence -> occurrence.conditions().size()))
            .filter(occurrence -> occurrence.spot().own()
                || chosen.stream().noneMatch(other -> occurrence.conditions().containsAll(other.conditions())))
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
     * What a selection set of a field needs.
     *
     * @param spot     the selection set
     * @param object   the only type of object that needs it, or null
     * @param typename whether it needs {@code __typename}
     * @param below    what the selection sets of its fields need
     */
    private record Need(Spot spot, @Nullable String object, boolean typename, List<Need> below) {

        boolean isNeeded() {
            return typename || !below.isEmpty();
        }
    }
}
