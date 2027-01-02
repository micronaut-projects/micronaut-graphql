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
package io.micronaut.graphql.microprofile;

import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.core.annotation.AnnotationUtil;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.naming.NameUtils;
import io.micronaut.core.order.Ordered;
import io.micronaut.graphql.annotation.Argument;
import io.micronaut.graphql.annotation.Batched;
import io.micronaut.graphql.annotation.Field;
import io.micronaut.graphql.annotation.GraphQLName;
import io.micronaut.graphql.annotation.Mutation;
import io.micronaut.graphql.annotation.Query;
import io.micronaut.graphql.annotation.Subscription;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.ElementQuery;
import io.micronaut.inject.ast.MethodElement;
import io.micronaut.inject.ast.ParameterElement;
import io.micronaut.inject.ast.PropertyElement;
import io.micronaut.inject.visitor.TypeElementVisitor;
import io.micronaut.inject.visitor.VisitorContext;

import java.lang.annotation.Annotation;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Completes the mapping of a MicroProfile GraphQL {@code @GraphQLApi} before the annotation
 * processor of Micronaut GraphQL binds it:
 *
 * <ul>
 *     <li>names a query, a mutation or a subscription as MicroProfile GraphQL does: by its
 *     annotation, by {@code @Name}, by the {@code @JsonbProperty} of JSON-B, or by the method's
 *     name without a {@code get} or {@code is} prefix for a query or a field, and without a
 *     {@code set} prefix for a mutation;</li>
 *     <li>makes a method with a {@code @Source} parameter a {@link Field} of the source's type,
 *     named the same way or by the name of {@code @Source}, and {@link Batched} if the
 *     parameter is a list of sources, as well as a root field if it is a {@code @Query} or a
 *     {@code @Mutation};</li>
 *     <li>maps the classes of the model that the resolvers use, but that another module compiled,
 *     as {@link MicroProfileModelVisitor} maps those of this module, so that the schema names and
 *     leaves out their fields as their introspections do;</li>
 *     <li>makes the value of a method or an argument with {@code @DateFormat} or {@code @NumberFormat}
 *     a {@code String}, formatted and parsed with the pattern and the locale of the annotation;</li>
 *     <li>fails the build for an annotation where MicroProfile GraphQL does not allow it, rather than
 *     ignoring what it changes.</li>
 * </ul>
 *
 * <p>{@link MicroProfileModelVisitor} maps the model classes of the module.</p>
 *
 * @since 6.0.0
 */
@Internal
public final class MicroProfileGraphQLVisitor implements TypeElementVisitor<Object, Object> {

    private static final String PACKAGE = MicroProfileAnnotationMapper.PACKAGE;
    private static final String GRAPHQL_API = PACKAGE + "GraphQLApi";
    private static final String NAME = PACKAGE + "Name";
    private static final String SOURCE = PACKAGE + "Source";
    private static final String IGNORE = PACKAGE + "Ignore";
    private static final String SINGLETON = "jakarta.inject.Singleton";

    private static final Map<String, Class<? extends Annotation>> OPERATIONS = Map.of(
        PACKAGE + "Query", Query.class,
        PACKAGE + "Mutation", Mutation.class,
        PACKAGE + "Subscription", Subscription.class,
        SmallRyeSubscriptionMapper.SUBSCRIPTION, Subscription.class);

    private static final String DEFAULT_VALUE = PACKAGE + "DefaultValue";
    /**
     * The prefixes left out of the names of queries and fields, as of getters.
     */
    private static final List<String> GETTER_PREFIXES = List.of("get", "is");
    /**
     * The prefix left out of the names of mutations, as of setters.
     */
    private static final List<String> SETTER_PREFIXES = List.of("set");

    /**
     * The classes visited by the compilation, which an incremental KSP compilation limits to those
     * of the files that changed.
     */
    private final Set<String> visited = new HashSet<>();

    @Override
    public Set<String> getSupportedAnnotationNames() {
        return Set.of(GRAPHQL_API);
    }

    @Override
    public int getOrder() {
        // before the annotation processor of Micronaut GraphQL binds the methods: the visitors
        // with the highest order run first
        return Ordered.LOWEST_PRECEDENCE;
    }

    @Override
    public VisitorKind getVisitorKind() {
        // in the aggregating processor, which javac then gives the classes annotated with the
        // @GraphQLApi of MicroProfile GraphQL, so that the processor of Micronaut GraphQL sees them
        return VisitorKind.AGGREGATING;
    }

    @Override
    public void visitClass(ClassElement element, VisitorContext context) {
        if (!element.hasAnnotation(GRAPHQL_API)) {
            return;
        }
        visited.add(element.getName());
        if (element.hasDeclaredAnnotation(DependentTransformer.DEPENDENT)) {
            // MicroProfile GraphQL treats a @Dependent endpoint as if it were a singleton, so that
            // its state lasts from one call to the next; a @Dependent bean that it injects is not
            element.removeAnnotation(CdiScopeTransformer.PROTOTYPE);
            element.removeAnnotation(DependentTransformer.DEPENDENT);
            element.annotate(SINGLETON);
        }
        // the classes of the model that another module compiled: MicroProfileModelVisitor maps those of this one
        Set<String> seen = new HashSet<>();
        for (MethodElement method : element.getEnclosedElements(ElementQuery.ALL_METHODS)) {
            mapModel(method.getGenericReturnType(), seen, context);
            for (ParameterElement parameter : method.getParameters()) {
                mapModel(parameter.getGenericType(), seen, context);
            }
        }
    }

    @Override
    public void visitMethod(MethodElement method, VisitorContext context) {
        if (!method.getOwningType().hasAnnotation(GRAPHQL_API) || method.hasAnnotation(IGNORE)) {
            return;
        }
        if (mapValues(method, context) && !mapOperation(method)) {
            mapSource(method);
        }
    }

    /**
     * Maps the formats, the names and the default values of a method and its parameters.
     *
     * @return whether MicroProfile GraphQL allows their annotations, which otherwise fail the build
     */
    private static boolean mapValues(MethodElement method, VisitorContext context) {
        if (!FormatMapping.map(method, context) || !IdTypes.check(method, context)) {
            return false;
        }
        // as NamePrecedenceVisitor did in the isolating processor, if that saw the class
        NamePrecedenceVisitor.preferName(method);
        if (method.hasAnnotation(DEFAULT_VALUE)) {
            context.fail("@DefaultValue of MicroProfile GraphQL is supported on the arguments of a method only", method);
            return false;
        }
        for (ParameterElement parameter : method.getParameters()) {
            if (!FormatMapping.map(parameter, context) || !IdTypes.check(parameter, context) || !defaultValue(parameter, context)) {
                return false;
            }
        }
        return true;
    }

    /**
     * Names the query, the mutation or the subscription that a method is, if it is one.
     *
     * @return whether it is a subscription, which is not a field of its source too
     */
    private static boolean mapOperation(MethodElement method) {
        for (Map.Entry<String, Class<? extends Annotation>> operation : OPERATIONS.entrySet()) {
            if (method.hasAnnotation(operation.getKey())) {
                // a query is named as a getter is, and a mutation as a setter is
                List<String> prefixes = operation.getValue() == Mutation.class ? SETTER_PREFIXES : GETTER_PREFIXES;
                String name = method.stringValue(operation.getKey()).filter(s -> !s.isEmpty())
                    .orElseGet(() -> fieldName(method, prefixes));
                method.annotate(operation.getValue(), builder -> builder.value(name));
                return operation.getValue() == Subscription.class;
            }
        }
        return false;
    }

    /**
     * Makes a method with a {@code @Source} parameter a field of the type of the source.
     */
    private static void mapSource(MethodElement method) {
        // a @Query or a @Mutation with a source is a root field too, which takes the source as an argument;
        // the field of the source's type is named as a getter is, even for a mutation
        Optional<ParameterElement> source = Arrays.stream(method.getParameters())
            .filter(parameter -> parameter.hasAnnotation(SOURCE)).findFirst();
        if (source.isEmpty() || method.hasAnnotation(Field.class)) {
            return;
        }
        String name = source.get().stringValue(SOURCE, "name").filter(s -> !s.isEmpty())
            .orElseGet(() -> fieldName(method, GETTER_PREFIXES));
        method.annotate(Field.class, builder -> builder.value(name));
        if (source.get().getType().isAssignable(Collection.class)) {
            // the sources of all the objects of the field, at once; the root field of a
            // query or a mutation takes them as a list argument, and is not batched
            method.annotate(Batched.class);
        }
    }

    /**
     * Maps the {@code @GraphQLApi} classes that the compilation did not visit, which an incremental
     * KSP compilation does not give the visitors when their files did not change, but whose
     * resolvers the processor of Micronaut GraphQL binds when it finishes, after this visitor.
     */
    @Override
    public void finish(VisitorContext context) {
        for (String name : KspClasses.classes(context)) {
            if (visited.contains(name)) {
                continue;
            }
            ClassElement element = context.getClassElement(name).filter(type -> type.hasAnnotation(GRAPHQL_API)).orElse(null);
            if (element == null) {
                continue;
            }
            visitClass(element, context);
            for (MethodElement method : element.getEnclosedElements(ElementQuery.ALL_METHODS)) {
                if (method.getOwningType().getName().equals(name)) {
                    visitMethod(method, context);
                }
            }
        }
    }

    /**
     * Gives an argument the default value of {@code @DefaultValue}, which MicroProfile GraphQL
     * reads as the value itself for a string, and as JSON otherwise, as a GraphQL value, and makes
     * it nullable.
     *
     * @return whether the default value, if any, is supported
     */
    private static boolean defaultValue(ParameterElement parameter, VisitorContext context) {
        Optional<String> value = parameter.stringValue(DEFAULT_VALUE);
        if (value.isEmpty()) {
            return true;
        }
        String literal = DefaultValueConverter.toGraphQLLiteral(value.get(), parameter, context);
        if (literal == null) {
            return false;
        }
        parameter.annotate(Argument.class, builder -> builder.member("defaultValue", literal));
        // as MicroProfile GraphQL makes it: an argument with a default value is nullable, even a
        // primitive or a @NonNull one, so that a client may leave it out or send null for the default
        parameter.annotate(AnnotationUtil.NULLABLE);
        return true;
    }

    /**
     * Maps a class of the model that the resolvers use, as {@link MicroProfileModelVisitor} maps
     * the classes it sees, and the classes it reaches: those of its properties, of its type
     * arguments, and of the subtypes of a sealed type. The classes of a module are mapped again,
     * to the same annotations.
     */
    private static void mapModel(ClassElement type, Set<String> seen, VisitorContext context) {
        if (type.isArray()) {
            mapModel(type.fromArray(), seen, context);
            return;
        }
        for (ClassElement argument : type.getTypeArguments().values()) {
            mapModel(argument, seen, context);
        }
        String name = type.getName();
        if (type.isPrimitive() || name.startsWith("java.") || name.startsWith("javax.") || name.startsWith("kotlin.")
            || !seen.add(name)) {
            return;
        }
        // the declaration of the class: the annotations added to a use of it, such as the type of a
        // parameter, would be annotations of that type use only
        ClassElement declaration = context.getClassElement(name).orElse(type);
        MicroProfileModelVisitor.map(declaration, true, context);
        for (PropertyElement property : declaration.getBeanProperties()) {
            mapModel(property.getGenericType(), seen, context);
        }
        for (ClassElement subtype : declaration.getPermittedSubclasses()) {
            mapModel(subtype, seen, context);
        }
    }

    /**
     * @param prefixes the prefixes to leave out of the name of the method
     * @return the name of the field that a method without a name in its annotation has
     */
    private static String fieldName(MethodElement method, List<String> prefixes) {
        // as @Name, or else @JsonbProperty of JSON-B, maps it
        // the annotations of the method itself, as the @Name of its class is not one of its operations
        AnnotationMetadata annotations = method.getMethodAnnotationMetadata();
        Optional<String> named = annotations.stringValue(NAME).filter(s -> !s.isEmpty())
            .or(() -> annotations.stringValue(GraphQLName.class).filter(s -> !s.isEmpty()));
        if (named.isPresent()) {
            return named.get();
        }
        String name = method.getName();
        ClassElement returnType = method.getReturnType();
        boolean isBooleanReturn = "boolean".equals(returnType.getName()) || "java.lang.Boolean".equals(returnType.getName());
        for (String prefix : prefixes) {
            if ("is".equals(prefix) && !isBooleanReturn) {
                continue;
            }
            if (name.length() > prefix.length() && name.startsWith(prefix) && Character.isUpperCase(name.charAt(prefix.length()))) {
                return Objects.requireNonNull(NameUtils.decapitalize(name.substring(prefix.length())));
            }
        }
        return name;
    }
}
