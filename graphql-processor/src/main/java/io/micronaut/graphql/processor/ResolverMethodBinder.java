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

import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.core.annotation.AnnotationValue;
import io.micronaut.core.expressions.EvaluatedExpressionReference;
import io.micronaut.graphql.annotation.Argument;
import io.micronaut.graphql.annotation.Batched;
import io.micronaut.graphql.annotation.ContextValue;
import io.micronaut.graphql.annotation.Field;
import io.micronaut.graphql.annotation.Mutation;
import io.micronaut.graphql.annotation.Query;
import io.micronaut.graphql.annotation.Source;
import io.micronaut.graphql.annotation.Subscription;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.Element;
import io.micronaut.inject.ast.MethodElement;
import io.micronaut.inject.ast.ParameterElement;
import io.micronaut.inject.visitor.VisitorContext;
import org.jspecify.annotations.Nullable;

import java.lang.annotation.Annotation;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Binds a method of a {@code @GraphQLApi} class to the field that one of its annotations declares it
 * resolves, and checks the method on its own, without a schema.
 *
 * @since 6.0.0
 */
final class ResolverMethodBinder {

    private static final Map<Class<? extends Annotation>, ResolverBinding.Kind> KINDS = Map.of(
            Query.class, ResolverBinding.Kind.QUERY,
            Mutation.class, ResolverBinding.Kind.MUTATION,
            Subscription.class, ResolverBinding.Kind.SUBSCRIPTION,
            Field.class, ResolverBinding.Kind.FIELD);

    private final MethodElement method;
    private final Class<? extends Annotation> annotation;
    private final VisitorContext context;
    private final Reporter reporter;
    private final ResolverBinding.Kind kind;
    /**
     * Whether the method is also a {@code @Field} method, whose {@code @Source} is an argument of
     * the root field.
     */
    private final boolean sourceArgument;
    private final boolean batched;

    private ResolverMethodBinder(MethodElement method, Class<? extends Annotation> annotation, VisitorContext context, Reporter reporter) {
        this.method = method;
        this.annotation = annotation;
        this.context = context;
        this.reporter = reporter;
        this.kind = KINDS.get(annotation);
        this.sourceArgument = kind != ResolverBinding.Kind.FIELD && method.hasStereotype(Field.class);
        this.batched = method.hasAnnotation(Batched.class) && !sourceArgument;
    }

    /**
     * @param method   a method
     * @param context  the visitor context
     * @param reporter what the problems of the method are reported to
     * @return the bindings of the method: none if it resolves no field, or has a problem, which was
     * reported, one, or, for a {@code @Query} or {@code @Mutation} that is also a {@code @Field}, a
     * root field that takes the {@code @Source} as an argument and the field of the source's type
     */
    static List<ResolverBinding> bindings(MethodElement method, VisitorContext context, Reporter reporter) {
        List<Class<? extends Annotation>> annotations = new ArrayList<>(2);
        for (Class<? extends Annotation> candidate : List.of(Query.class, Mutation.class, Subscription.class, Field.class)) {
            if (method.hasStereotype(candidate)) {
                annotations.add(candidate);
            }
        }
        if (annotations.isEmpty()) {
            checkNoResolver(method, reporter);
            return List.of();
        }
        if (annotations.size() == 2 && annotations.get(1) == Field.class && annotations.get(0) != Subscription.class) {
            ResolverBinding field = new ResolverMethodBinder(method, Field.class, context, reporter).binding();
            if (field == null) {
                return List.of();
            }
            ResolverBinding root = new ResolverMethodBinder(method, annotations.get(0), context, reporter).binding();
            return root == null ? List.of(field) : List.of(root, field);
        }
        if (annotations.size() > 1) {
            reporter.fail("A method can have only one of @Query, @Mutation, @Subscription and @Field, or both @Query or"
                    + " @Mutation and @Field", method);
            return List.of();
        }
        ResolverBinding binding = new ResolverMethodBinder(method, annotations.get(0), context, reporter).binding();
        return binding == null ? List.of() : List.of(binding);
    }

    /**
     * @return the binding of the method, or {@code null} if it has a problem, which was reported
     */
    private @Nullable ResolverBinding binding() {
        if (!checkMethod()) {
            return null;
        }
        Parameters parameters = parameters();
        if (parameters == null) {
            return null;
        }
        String fieldName = method.stringValue(annotation).filter(s -> !s.isEmpty()).orElse(method.getName());
        return kind == ResolverBinding.Kind.FIELD ? fieldBinding(fieldName, parameters) : rootBinding(fieldName, parameters);
    }

    /**
     * Fails for the annotations of a {@code @Field} method on a method that resolves no field.
     */
    private static void checkNoResolver(MethodElement method, Reporter reporter) {
        if (method.hasAnnotation(Batched.class)) {
            reporter.fail("@Batched applies only to @Field methods", method);
        }
        for (ParameterElement parameter : method.getParameters()) {
            if (parameter.hasAnnotation(Source.class)) {
                reporter.fail("@Source applies only to parameters of @Field methods", parameter);
            }
        }
    }

    /**
     * @return whether the method can be a resolver method of the kind, whatever its parameters
     */
    private boolean checkMethod() {
        if (method.isPrivate() || method.isStatic()) {
            reporter.fail("A resolver method must be a non-private instance method", method);
            return false;
        }
        if (!checkAccess()) {
            return false;
        }
        ClassElement returned = method.getGenericReturnType();
        if (JavaTypes.isBlockingFuture(returned)) {
            reporter.fail("A resolver method cannot return a Future that is not a CompletionStage, as it cannot be awaited"
                    + " without blocking. Return a CompletionStage, or the value itself", method);
            return false;
        }
        ClassElement inner = JavaTypes.singleValue(returned);
        if (inner != null && (JavaTypes.isSingle(inner) || JavaTypes.isMulti(inner))) {
            // the runtime awaits only the outer CompletionStage or Publisher, which would leave GraphQL Java the inner one
            reporter.fail("A resolver method cannot return a " + inner.getName() + " inside a " + returned.getName()
                    + ", as only the outer one is awaited. Return the value in one CompletionStage or Publisher", method);
            return false;
        }
        if (batched && kind != ResolverBinding.Kind.FIELD) {
            reporter.fail("@Batched applies only to @Field methods", method);
            return false;
        }
        return true;
    }

    /**
     * @return whether the access annotations of the method, and those of its class, can be checked
     */
    private boolean checkAccess() {
        AnnotationMetadata declared = method.getDeclaredMetadata();
        AnnotationMetadata bean = method.getOwningType().getDeclaredMetadata();
        if (hasSecuredExpression(declared) || hasSecuredExpression(bean)) {
            // the rules of a resolver are checked for each field, against the roles of the user
            reporter.fail("The @Secured rule of a resolver method is an expression, which resolver methods do not support."
                    + " Use roles, isAuthenticated(), isAnonymous() or denyAll()", method);
            return false;
        }
        if (mixesAccessAnnotations(declared) || mixesAccessAnnotations(bean)) {
            // Micronaut Security maps @RolesAllowed to @Secured with the same values, which are not rules of their own.
            // A @Secured with other values, even only some of the roles, is declared of its own
            reporter.fail("The resolver method, or its bean, has both @RolesAllowed and @Secured with rules of its own,"
                    + " which cannot be combined. Use one of them", method);
            return false;
        }
        return true;
    }

    /**
     * @return the parameters of the method, or {@code null} if one is not valid, which was reported
     */
    private @Nullable Parameters parameters() {
        ParameterElement source = null;
        List<ResolverBinding.ArgumentBinding> arguments = new ArrayList<>();
        ParameterElement[] parameters = method.getParameters();
        for (int i = 0; i < parameters.length; i++) {
            ParameterElement parameter = parameters[i];
            boolean isSource = parameter.hasAnnotation(Source.class);
            if (isSource && !sourceArgument) {
                if (!checkSource(parameter, source)) {
                    return null;
                }
                source = parameter;
            } else if (!checkParameter(parameter)) {
                return null;
            } else if (isSource || isArgument(parameter)) {
                // the source that is an argument of a root field is named as any argument is, as the runtime reads it
                String name = argumentName(parameter, i);
                if (name == null) {
                    return null;
                }
                arguments.add(new ResolverBinding.ArgumentBinding(parameter, name));
            }
        }
        return new Parameters(source, arguments);
    }

    private boolean checkSource(ParameterElement parameter, @Nullable ParameterElement previous) {
        if (kind != ResolverBinding.Kind.FIELD) {
            reporter.fail("@Source applies only to parameters of @Field methods", parameter);
            return false;
        }
        if (previous != null) {
            reporter.fail("A @Field method can have only one @Source parameter", parameter);
            return false;
        }
        return true;
    }

    /**
     * @param parameter a parameter that is not the {@code @Source}
     */
    private boolean checkParameter(ParameterElement parameter) {
        if (batched && !JavaTypes.isBatchEnvironment(parameter.getGenericType())) {
            reporter.fail("A @Batched method takes no field arguments. Its parameters are the @Source list and,"
                    + " optionally, a GraphQLRequest, Locale, HttpRequest, Authentication or other Principal, or BatchLoaderEnvironment", parameter);
            return false;
        }
        if (!batched && parameter.getGenericType().getName().equals(JavaTypes.BATCH_LOADER_ENVIRONMENT)) {
            reporter.fail("Only a @Batched method can take a BatchLoaderEnvironment", parameter);
            return false;
        }
        return true;
    }

    private boolean isArgument(ParameterElement parameter) {
        return !batched && !parameter.hasAnnotation(ContextValue.class) && !JavaTypes.isEnvironment(parameter.getGenericType());
    }

    /**
     * @param parameter a parameter that is an argument of a field
     * @param index     its index
     * @return the name of the argument: that of {@code @Argument}, else of {@code @GraphQLName}, else the parameter's,
     * or {@code null} if nothing names it, which was reported
     */
    private @Nullable String argumentName(ParameterElement parameter, int index) {
        String name = parameter.stringValue(Argument.class).filter(s -> !s.isEmpty())
                .orElseGet(() -> JavaTypes.graphQLName(parameter, ""));
        if (!name.isEmpty()) {
            return name;
        }
        String nameless = ParameterNames.problem(parameter, index, context);
        if (nameless != null) {
            // the method itself has no source
            reporter.fail(nameless, method.getOwningType());
            return null;
        }
        return parameter.getName();
    }

    private @Nullable ResolverBinding rootBinding(String fieldName, Parameters parameters) {
        if (kind == ResolverBinding.Kind.SUBSCRIPTION && !JavaTypes.isMulti(method.getGenericReturnType())) {
            reporter.fail("A @Subscription method must return a Publisher, a Flow.Publisher or a Kotlin Flow", method);
            return null;
        }
        return new ResolverBinding(kind, method.getOwningType(), method, kind.operation(), fieldName, null, null, false,
                parameters.arguments());
    }

    private @Nullable ResolverBinding fieldBinding(String fieldName, Parameters parameters) {
        ParameterElement source = parameters.source();
        if (source == null) {
            reporter.fail("A @Field method needs a @Source parameter, which receives the object whose field it resolves", method);
            return null;
        }
        ClassElement sourceType = source.getGenericType();
        if (batched) {
            if (!checkBatchedSource(source)) {
                return null;
            }
            sourceType = JavaTypes.elementType(sourceType);
            if (!checkBatchedResult(source, sourceType)) {
                return null;
            }
        }
        String explicitType = method.stringValue(Field.class, "type").filter(s -> !s.isEmpty()).orElse(null);
        String typeName = explicitType != null ? explicitType : JavaTypes.graphQLName(sourceType);
        if (explicitType == null) {
            method.annotate(Field.class, builder -> builder.member("type", typeName));
        }
        return new ResolverBinding(kind, method.getOwningType(), method, typeName, fieldName, source, sourceType,
                batched, parameters.arguments());
    }

    private boolean checkBatchedSource(ParameterElement source) {
        ClassElement sourceType = source.getGenericType();
        if (!JavaTypes.isCollection(sourceType) || sourceType.isArray()) {
            reporter.fail("The @Source parameter of a @Batched method must be a List or a Set of the objects", source);
            return false;
        }
        // the objects are given as a LinkedHashSet to a parameter that is a Set, and as a List otherwise
        String declared = sourceType.getName();
        String given = isSet(sourceType) ? "java.util.LinkedHashSet" : "java.util.List";
        if (context.getClassElement(given).filter(collection -> collection.isAssignable(declared)).isEmpty()) {
            reporter.fail("The @Source parameter of a @Batched method must be a List or a Set of the objects, or a type that"
                    + " they are given as: a " + given + ", which " + declared + " is not", source);
            return false;
        }
        return true;
    }

    /**
     * @param source     the {@code @Source} parameter
     * @param sourceType the type of the objects it has
     */
    private boolean checkBatchedResult(ParameterElement source, ClassElement sourceType) {
        ClassElement rawResult = method.isSuspend() ? JavaTypes.unwrapSuspendResult(method) : method.getGenericReturnType();
        ClassElement result = GraphQLApiVisitor.unwrapSingle(rawResult);
        if (!JavaTypes.isMap(result) && !JavaTypes.isList(result) && !JavaTypes.isMulti(result)) {
            reporter.fail("A @Batched method must return a Map from each object to its value, or a List of values in the"
                    + " order of the objects, directly or in a CompletionStage or Publisher", method);
            return false;
        }
        if (isSet(source.getGenericType()) && !JavaTypes.isMap(result)) {
            reporter.fail("A @Batched method with a @Source Set must return a Map, because a Set does not preserve"
                    + " the order of the source objects", source);
            return false;
        }
        List<ClassElement> entries = JavaTypes.typeArguments(result);
        ClassElement key = JavaTypes.isMap(result) && !entries.isEmpty() ? entries.get(0) : null;
        // the values are looked up by each object, so a map keyed by anything else finds none of them
        if (key != null && !JavaTypes.isUntyped(key) && !JavaTypes.isUntyped(sourceType)
                && !sourceType.isAssignable(key.getName())) {
            reporter.fail("A @Batched method that returns a Map must key it by the objects of its @Source parameter: a "
                    + sourceType.getName() + " is not a " + key.getName(), method);
            return false;
        }
        return true;
    }

    private static boolean isSet(ClassElement type) {
        return type.isAssignable("java.util.Set");
    }

    private static boolean mixesAccessAnnotations(AnnotationMetadata metadata) {
        if (!metadata.hasStereotype(JavaTypes.ROLES_ALLOWED) || !metadata.hasStereotype(JavaTypes.SECURED)) {
            return false;
        }
        Set<String> rules = new HashSet<>(Arrays.asList(metadata.stringValues(JavaTypes.SECURED)));
        Set<String> roles = new HashSet<>(Arrays.asList(metadata.stringValues(JavaTypes.ROLES_ALLOWED)));
        return !rules.equals(roles);
    }

    private static boolean hasSecuredExpression(AnnotationMetadata metadata) {
        AnnotationValue<Annotation> secured = metadata.getAnnotation(JavaTypes.SECURED);
        if (secured == null) {
            return false;
        }
        for (Object value : secured.getValues().values()) {
            if (containsExpression(value)) {
                return true;
            }
        }
        for (String rule : metadata.stringValues(JavaTypes.SECURED)) {
            if (rule.contains("#{")) {
                return true;
            }
        }
        return false;
    }

    private static boolean containsExpression(@Nullable Object value) {
        if (value instanceof EvaluatedExpressionReference) {
            return true;
        }
        if (value instanceof Object[] array) {
            for (Object element : array) {
                if (containsExpression(element)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * The parameters of a resolver method that are not bound from the execution.
     *
     * @param source    the {@code @Source} parameter, if any
     * @param arguments the parameters bound to field arguments, and their GraphQL names
     */
    private record Parameters(@Nullable ParameterElement source, List<ResolverBinding.ArgumentBinding> arguments) {
    }

    /**
     * Reports a problem of a resolver method.
     */
    @FunctionalInterface
    interface Reporter {

        /**
         * @param message the message
         * @param element the element that causes it
         */
        void fail(String message, @Nullable Element element);
    }
}
