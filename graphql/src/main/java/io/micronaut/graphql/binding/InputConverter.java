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
package io.micronaut.graphql.binding;

import graphql.GraphQLContext;
import graphql.GraphqlErrorException;
import graphql.execution.ValuesResolver;
import graphql.schema.DataFetchingEnvironment;
import graphql.schema.GraphQLInputObjectField;
import graphql.schema.GraphQLInputObjectType;
import graphql.schema.GraphQLInputType;
import graphql.schema.GraphQLList;
import graphql.schema.GraphQLScalarType;
import graphql.schema.GraphQLType;
import graphql.schema.GraphQLTypeUtil;
import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.core.beans.BeanIntrospection;
import io.micronaut.core.beans.BeanIntrospector;
import io.micronaut.core.beans.BeanProperty;
import io.micronaut.core.convert.ConversionService;
import io.micronaut.core.type.Argument;
import io.micronaut.core.type.DefaultArgument;
import io.micronaut.core.type.GenericPlaceholder;
import io.micronaut.core.type.WildcardArgument;
import io.micronaut.graphql.GraphQLErrorType;
import io.micronaut.graphql.InputValue;
import io.micronaut.graphql.annotation.GraphQLIgnore;
import io.micronaut.graphql.annotation.GraphQLInputDefault;
import io.micronaut.graphql.annotation.GraphQLName;
import io.micronaut.inject.annotation.AnnotationMetadataHierarchy;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.lang.reflect.Array;
import java.math.BigInteger;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZonedDateTime;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Converts the coerced value of an argument, as GraphQL Java gives it, to the type of the
 * parameter it binds to. Input objects arrive as maps and are built through bean introspection,
 * so no reflection is used.
 *
 * @since 6.0.0
 */
final class InputConverter {

    static final int MAX_DEPTH = 64;

    private static final Logger LOG = LoggerFactory.getLogger(InputConverter.class);

    /**
     * The {@code @DefaultValue} of MicroProfile GraphQL, whose API this module does not depend on.
     */
    private static final String MICROPROFILE_DEFAULT_VALUE = "org.eclipse.microprofile.graphql.DefaultValue";
    /**
     * The member of {@code @GraphQLName} and {@code @GraphQLIgnore} for the input type of a class.
     */
    private static final String INPUT = "input";

    private static final ClassValue<InputPlan<?>> PLANS = new ClassValue<>() {
        @Override
        protected InputPlan<?> computeValue(Class<?> type) {
            return InputPlan.of(type);
        }
    };

    private final ConversionService conversionService;
    /**
     * The constructor parameter or property that the annotation processor bound each input
     * field to, by field, keyed by {@code inputType|className} (or {@code className} as fallback).
     */
    private final Map<String, Map<String, String>> boundProperties;
    /**
     * The input field that sets each constructor parameter or property of an input type and class,
     * by its Java name: those the annotation processor bound, empty for a pair it bound none of.
     */
    private final Map<String, Map<String, String>> boundFields = new ConcurrentHashMap<>();

    /**
     * @param conversionService the conversion service
     */
    InputConverter(ConversionService conversionService) {
        this(conversionService, Map.of());
    }

    /**
     * @param conversionService the conversion service
     * @param boundProperties   the constructor parameter or property that each input field
     *                          sets, by field, by the name of the class it builds
     */
    InputConverter(ConversionService conversionService, Map<String, Map<String, String>> boundProperties) {
        this.conversionService = conversionService;
        this.boundProperties = boundProperties;
    }

    /**
     * Reads the lines of the indexes of the annotation processor: an input field that modules
     * compiled separately bound to properties of different names is left to the introspection.
     *
     * @param lines the {@code inputType|class#field=property} (or {@code class#field=property}) lines
     * @return the property that each input field sets, by field, keyed by {@code inputType|class} (or {@code class})
     */
    static Map<String, Map<String, String>> boundProperties(Iterable<String> lines) {
        Map<String, Map<String, String>> properties = new HashMap<>();
        Set<String> ambiguous = new HashSet<>();
        for (String line : lines) {
            int hash = line.indexOf('#');
            int equals = line.indexOf('=', hash + 1);
            if (hash <= 0 || equals <= hash + 1 || equals == line.length() - 1) {
                continue;
            }
            String owner = line.substring(0, hash);
            String field = line.substring(hash + 1, equals);
            String property = line.substring(equals + 1);
            String previous = properties.computeIfAbsent(owner, name -> new HashMap<>()).putIfAbsent(field, property);
            if (previous != null && !previous.equals(property)) {
                ambiguous.add(owner + "#" + field);
            }
        }
        Map<String, Map<String, String>> unambiguous = new HashMap<>();
        properties.forEach((owner, fields) -> {
            Map<String, String> kept = new HashMap<>(fields);
            kept.keySet().removeIf(field -> ambiguous.contains(owner + "#" + field));
            if (!kept.isEmpty()) {
                unambiguous.put(owner, Map.copyOf(kept));
            }
        });
        return Map.copyOf(unambiguous);
    }

    /**
     * @return the conversion service, which also formats the values of fields
     */
    ConversionService conversionService() {
        return conversionService;
    }

    /**
     * Converts the value of a field argument, which may have been omitted. A value that cannot
     * be converted is the client's error: it is reported as a {@link GraphQLErrorType#BAD_REQUEST}
     * error that names the argument, or the input field or list element within it, and the type
     * expected.
     *
     * @param name    the name of the argument
     * @param present whether the value was sent
     * @param value   the value
     * @param target  the type to convert to
     * @param graphQLType the GraphQL type of the argument, if known
     * @param environment the environment of the field, whose context and locale the scalars read
     *                    default values with
     * @return the converted value
     * @throws GraphqlErrorException if the value cannot be converted
     */
    @Nullable Object convertArgument(String name, boolean present, @Nullable Object value, Argument<?> target,
                                     @Nullable GraphQLInputType graphQLType, @Nullable DataFetchingEnvironment environment) {
        try {
            return convert(present, value, target, graphQLType, environment, 0);
        } catch (InvalidInputException e) {
            throw e.toGraphQLError(name);
        }
    }

    /**
     * Converts a value that may have been omitted.
     *
     * @param present whether the value was sent
     * @param value   the value
     * @param target  the type to convert to
     * @return the converted value
     */
    @Nullable Object convert(boolean present, @Nullable Object value, Argument<?> target) {
        try {
            return convert(present, value, target, null, null, 0);
        } catch (InvalidInputException e) {
            throw e.failure();
        }
    }

    /**
     * Converts the value of an argument or an input field, which may not have been sent.
     *
     * @param present     whether the value was sent
     * @param value       the value
     * @param target      the type to convert to
     * @param graphQLType the GraphQL type of the value, if known, which tells a scalar that a
     *                    collection class maps to from a list
     * @return the converted value
     */
    @Nullable Object convert(boolean present, @Nullable Object value, Argument<?> target, @Nullable GraphQLInputType graphQLType) {
        try {
            return convert(present, value, target, graphQLType, null, 0);
        } catch (InvalidInputException e) {
            throw e.failure();
        }
    }

    private @Nullable Object convert(boolean present, @Nullable Object value, Argument<?> target,
                                     @Nullable GraphQLInputType graphQLType,
                                     @Nullable DataFetchingEnvironment environment, int depth) {
        if (target.getType() == InputValue.class) {
            return present ? convertWrapped(value, target, graphQLType, environment, depth) : InputValue.omitted();
        }
        return convert(value, target, graphQLType, environment, depth);
    }

    /**
     * Converts a value.
     *
     * @param value  the value
     * @param target the type to convert to
     * @return the converted value
     */
    @Nullable Object convert(@Nullable Object value, Argument<?> target) {
        try {
            return convert(value, target, null, null, 0);
        } catch (InvalidInputException e) {
            throw e.failure();
        }
    }

    private @Nullable Object convert(@Nullable Object value, Argument<?> target, @Nullable GraphQLInputType graphQLType,
                                     @Nullable DataFetchingEnvironment environment, int depth) {
        checkDepth(depth);
        Class<?> type = target.getType();
        if (isWrapper(type)) {
            return convertWrapped(value, target, graphQLType, environment, depth);
        }
        if (value == null || type == Object.class) {
            return value;
        }
        if (value instanceof Map<?, ?> map && !Map.class.isAssignableFrom(type)) {
            return instantiate(map, target, inputObjectType(unwrapNonNull(graphQLType)), environment, depth + 1);
        }
        if (value instanceof Collection<?> collection && isCollection(type)) {
            GraphQLType unwrapped = unwrapNonNull(graphQLType);
            return isScalarCollection(collection, type, unwrapped)
                    ? collection
                    : convertCollection(collection, target, elementType(unwrapped), environment, depth + 1);
        }
        return convertLeaf(value, target);
    }

    private static void checkDepth(int depth) {
        if (depth > MAX_DEPTH) {
            throw GraphqlErrorException.newErrorException()
                    .message("Input nesting exceeds the maximum depth of " + MAX_DEPTH)
                    .errorClassification(GraphQLErrorType.BAD_REQUEST)
                    .build();
        }
    }

    /**
     * @return whether the type holds a value or its absence, see {@link #convertWrapped}
     */
    private static boolean isWrapper(Class<?> type) {
        return type == InputValue.class
                || type == Optional.class
                || type == OptionalInt.class
                || type == OptionalLong.class
                || type == OptionalDouble.class;
    }

    private Object convertWrapped(@Nullable Object value, Argument<?> target, @Nullable GraphQLInputType graphQLType,
                                  @Nullable DataFetchingEnvironment environment, int depth) {
        Class<?> type = target.getType();
        if (type == InputValue.class) {
            // a value that was sent, or an element of a list, which is never omitted: an explicit null, or a value
            return InputValue.of(convert(value, FormattedValues.element(typeArgument(target), target), graphQLType, environment, depth));
        }
        if (type == Optional.class) {
            return Optional.ofNullable(convert(value, FormattedValues.element(typeArgument(target), target), graphQLType, environment, depth));
        }
        if (type == OptionalInt.class) {
            Integer converted = (Integer) convert(value, Argument.INT, graphQLType, environment, depth);
            return converted == null ? OptionalInt.empty() : OptionalInt.of(converted);
        }
        if (type == OptionalLong.class) {
            Long converted = (Long) convert(value, Argument.LONG, graphQLType, environment, depth);
            return converted == null ? OptionalLong.empty() : OptionalLong.of(converted);
        }
        // the last type that isWrapper accepts
        Double converted = (Double) convert(value, Argument.DOUBLE, graphQLType, environment, depth);
        return converted == null ? OptionalDouble.empty() : OptionalDouble.of(converted);
    }

    private static @Nullable GraphQLType unwrapNonNull(@Nullable GraphQLInputType graphQLType) {
        return graphQLType == null ? null : GraphQLTypeUtil.unwrapNonNull(graphQLType);
    }

    private static @Nullable GraphQLInputObjectType inputObjectType(@Nullable GraphQLType graphQLType) {
        return graphQLType instanceof GraphQLInputObjectType objectType ? objectType : null;
    }

    private static @Nullable GraphQLInputType elementType(@Nullable GraphQLType graphQLType) {
        return graphQLType instanceof GraphQLList list && list.getWrappedType() instanceof GraphQLInputType elementType ? elementType : null;
    }

    /**
     * Tells a collection that a scalar's coercer gave, such as a Point that is a list of
     * coordinates, or a case-insensitive set of tags: it is one value, kept as it is. Without the
     * GraphQL type, as for a context value, only a collection class that a GraphQL list is never
     * converted to is taken for one.
     *
     * @return whether the collection is the value of a scalar
     */
    private static boolean isScalarCollection(Collection<?> value, Class<?> type, @Nullable GraphQLType graphQLType) {
        return type.isInstance(value)
                && (graphQLType instanceof GraphQLScalarType || graphQLType == null && !isBuiltCollection(type));
    }

    /**
     * Converts the value of a scalar or an enum.
     */
    private Object convertLeaf(Object value, Argument<?> target) {
        Class<?> wrapper = target.getWrapperType();
        if (wrapper.isInstance(value)) {
            return value;
        }
        if (value instanceof OffsetDateTime dateTime) {
            // the DateTime scalar of a code-first schema gives an OffsetDateTime
            Class<?> type = target.getType();
            if (type == Instant.class) {
                return dateTime.toInstant();
            }
            if (type == ZonedDateTime.class) {
                return dateTime.toZonedDateTime();
            }
        }
        if (value instanceof BigInteger integer && wrapper == Long.class) {
            return convertLong(integer, target);
        }
        if (value instanceof CharSequence text && FormattedValues.isFormatted(target.getAnnotationMetadata())) {
            return parseFormatted(text, target);
        }
        return convertRequired(value, target);
    }

    /**
     * Converts the value of the BigInteger scalar, which MicroProfile GraphQL maps {@code long} and
     * {@code Long} to: a value beyond 64 bits is not cut to its low bits, as a conversion of the
     * number would.
     */
    private static Object convertLong(BigInteger value, Argument<?> target) {
        try {
            return value.longValueExact();
        } catch (ArithmeticException e) {
            throw new InvalidInputException(target, e, "expected a 64-bit integer");
        }
    }

    /**
     * Parses a date, a time or a number in the format of its {@code @Format}.
     */
    private Object parseFormatted(CharSequence value, Argument<?> target) {
        try {
            return FormattedValues.parse(value, target, conversionService);
        } catch (RuntimeException e) {
            // the message of the parse error tells the client what the format expects
            throw new InvalidInputException(target, e, e.getMessage());
        }
    }

    private Object convertRequired(Object value, Argument<?> target) {
        try {
            return NumberConversion.convertRequired(value, target, conversionService);
        } catch (RuntimeException e) {
            throw new InvalidInputException(target, e);
        }
    }

    private static boolean isCollection(Class<?> type) {
        return type.isArray() || Iterable.class.isAssignableFrom(type);
    }

    /**
     * @return whether the type is one that a GraphQL list is converted to, whose elements are
     * converted one by one: an array, or a collection type that a list or set built here is
     */
    private static boolean isBuiltCollection(Class<?> type) {
        return type.isArray()
                || type.isAssignableFrom(ArrayList.class)
                || type.isAssignableFrom(LinkedHashSet.class)
                || type.isAssignableFrom(HashSet.class);
    }

    private Object convertCollection(Collection<?> values, Argument<?> target, @Nullable GraphQLInputType element,
                                     @Nullable DataFetchingEnvironment environment, int depth) {
        checkDepth(depth);
        Class<?> type = target.getType();
        if (type.isArray()) {
            return convertArray(values, target, element, environment, depth);
        }
        Argument<?> elementArgument = FormattedValues.element(typeArgument(target), target);
        Collection<Object> converted = Set.class.isAssignableFrom(type)
                ? LinkedHashSet.newLinkedHashSet(values.size())
                : new ArrayList<>(values.size());
        int i = 0;
        for (Object value : values) {
            converted.add(element(value, elementArgument, element, environment, depth, i++));
        }
        return type.isInstance(converted) ? converted : copyTo(converted, target);
    }

    private Object convertArray(Collection<?> values, Argument<?> target, @Nullable GraphQLInputType element,
                                @Nullable DataFetchingEnvironment environment, int depth) {
        Class<?> componentType = target.getType().getComponentType();
        // has the type arguments of the component, such as those of List<Long>[], which its class
        // does not. A wildcard bounded by an array names no component
        Argument<?> component = target.componentType();
        component = FormattedValues.element(component == null ? Argument.of(componentType) : component, target);
        Object array = Array.newInstance(componentType, values.size());
        int i = 0;
        for (Object value : values) {
            Array.set(array, i, element(value, component, element, environment, depth, i));
            i++;
        }
        return array;
    }

    /**
     * Copies the elements of a list to a collection type that neither a list nor a hash set is.
     * The conversion service has no converter to a {@link java.util.SortedSet} or a {@link Deque}.
     */
    private Object copyTo(Collection<Object> elements, Argument<?> target) {
        Class<?> type = target.getType();
        if (type.isAssignableFrom(TreeSet.class)) {
            try {
                return new TreeSet<>(elements);
            } catch (ClassCastException | NullPointerException e) {
                // an element without an order: a value that is not Comparable, or null
                throw new InvalidInputException(target, e);
            }
        }
        if (type.isAssignableFrom(LinkedList.class)) {
            // has the null elements of the list, which an ArrayDeque refuses
            return new LinkedList<>(elements);
        }
        return convertRequired(elements, target);
    }

    private @Nullable Object element(@Nullable Object value, Argument<?> target, @Nullable GraphQLInputType graphQLType,
                                     @Nullable DataFetchingEnvironment environment, int depth, int index) {
        try {
            Object converted = convert(value, target, graphQLType, environment, depth);
            if (converted == null && target.isPrimitive()) {
                throw new InvalidInputException(target, new IllegalArgumentException("An array of " + target.getTypeName() + " has no null element"));
            }
            return converted;
        } catch (InvalidInputException e) {
            throw e.at("[" + index + "]");
        }
    }

    /**
     * Converts the value of a field that was sent. A primitive that the field sets, through the
     * constructor or a property, has the default value of its type when the field is null.
     */
    private @Nullable Object field(String name, @Nullable Object value, Argument<?> target,
                                   @Nullable GraphQLInputType graphQLType,
                                   @Nullable DataFetchingEnvironment environment, int depth) {
        try {
            Object converted = convert(true, value, target, graphQLType, environment, depth);
            return converted == null && target.isPrimitive() ? defaultPrimitiveValue(target.getType()) : converted;
        } catch (InvalidInputException e) {
            throw e.at("." + name);
        }
    }

    @SuppressWarnings("unchecked")
    private <T> T instantiate(Map<?, ?> values, Argument<T> target, @Nullable GraphQLInputObjectType objectType,
                              @Nullable DataFetchingEnvironment environment, int depth) {
        Map<String, String> bound = boundProperties.isEmpty() ? Map.of() : boundFieldsFor(target.getType(), objectType);
        InputPlan<T> plan = (InputPlan<T>) PLANS.get(target.getType());
        Map<String, Argument<?>> typeVariables = target.getTypeVariables();
        int argCount = plan.constructorArguments.length;
        Object[] arguments = new Object[argCount];
        int[] masks = plan.newMasks();

        for (int i = 0; i < argCount; i++) {
            ConstructorArgPlan argPlan = plan.constructorArguments[i];
            Argument<?> argType = resolveArgument(argPlan.argument, typeVariables);
            String name = argPlan.inputField(bound);
            if (name != null && values.containsKey(name)) {
                Object value = nullOrDefault(values.get(name), objectType, name, argType,
                        argPlan.argument.getAnnotationMetadata(), argPlan.nullTakesDefault, environment);
                if (value != null || !argPlan.nullTakesDefault) {
                    arguments[i] = field(name, value, argType, fieldType(objectType, name), environment, depth);
                    continue;
                }
            }
            arguments[i] = omittedConstructorValue(argType);
            KotlinDefaultConstructor.omit(masks, i);
        }

        T bean = plan.instantiate(arguments, masks);
        setProperties(bean, plan, values, bound, typeVariables, objectType, environment, depth);
        return bean;
    }

    /**
     * Sets the properties of an input object that its constructor does not.
     */
    private <T> void setProperties(T bean, InputPlan<T> plan, Map<?, ?> values, Map<String, String> bound, Map<String, Argument<?>> typeVariables,
                                   @Nullable GraphQLInputObjectType objectType, @Nullable DataFetchingEnvironment environment, int depth) {
        for (PropertyPlan<T> propPlan : plan.writableProperties) {
            String name = propPlan.inputField(bound);
            if (name != null && values.containsKey(name)) {
                Argument<?> propType = resolveArgument(propPlan.argument, typeVariables);
                Object value = nullOrDefault(values.get(name), objectType, name, propType,
                        propPlan.property.getAnnotationMetadata(), propPlan.nullTakesDefault, environment);
                if (value != null || !propPlan.nullTakesDefault) {
                    propPlan.property.set(bean, field(name, value, propType, fieldType(objectType, name), environment, depth));
                }
            } else if (name != null && InputValue.class.equals(propPlan.property.getType())) {
                // an omitted field is told apart from an explicit null, as for a constructor parameter
                propPlan.property.set(bean, InputValue.omitted());
            }
        }
    }

    /**
     * @param owner    the class that declares a parameter or a property
     * @param argument the parameter or property
     * @return whether an explicit null takes the default value, as if it was omitted: for a Kotlin
     * type that is not nullable, which refuses a null, unless the type tells a null itself
     */
    static boolean nullTakesDefault(Class<?> owner, Argument<?> argument) {
        return argument.isNonNull() && !isWrapper(argument.getType()) && KotlinClasses.isKotlin(owner);
    }

    /**
     * The value of an input field, which may have been sent as an explicit null: a primitive and a
     * Kotlin type that is not nullable, which cannot be null, and a field with the
     * {@code @DefaultValue} of MicroProfile GraphQL then take the default value of the field, as an
     * argument does; any other field is null, as GraphQL sends it, even one whose default value
     * {@code @Bindable(defaultValue = ...)} gives, which GraphQL Java gives an omitted field only.
     */
    private static @Nullable Object nullOrDefault(@Nullable Object value, @Nullable GraphQLInputObjectType objectType, String name,
                                                  Argument<?> target, AnnotationMetadata annotationMetadata, boolean nullTakesDefault,
                                                  @Nullable DataFetchingEnvironment environment) {
        if (value != null || objectType == null
                || !nullTakesDefault && !target.isPrimitive() && !hasMicroProfileDefault(annotationMetadata)) {
            return value;
        }
        GraphQLInputObjectField field = objectType.getField(name);
        if (field == null || !field.hasSetDefaultValue()) {
            return null;
        }
        return ValuesResolver.valueToInternalValue(field.getInputFieldDefaultValue(), field.getType(),
                environment == null ? GraphQLContext.getDefault() : environment.getGraphQlContext(),
                environment == null ? Locale.getDefault() : environment.getLocale());
    }

    /**
     * @return whether an input field has the {@code @DefaultValue} of MicroProfile GraphQL: as
     * {@code @GraphQLInputDefault} for a JSON object or list, or else the annotation itself, read
     * by its name, which Micronaut GraphQL for MicroProfile gives the element whose
     * {@code @Bindable} carries a simple default
     */
    private static boolean hasMicroProfileDefault(AnnotationMetadata annotationMetadata) {
        return annotationMetadata.hasAnnotation(GraphQLInputDefault.class) || annotationMetadata.hasAnnotation(MICROPROFILE_DEFAULT_VALUE);
    }

    private static @Nullable GraphQLInputType fieldType(@Nullable GraphQLInputObjectType objectType, String name) {
        GraphQLInputObjectField field = objectType == null ? null : objectType.getField(name);
        return field == null ? null : field.getType();
    }

    private Map<String, String> boundFieldsFor(Class<?> type, @Nullable GraphQLInputObjectType objectType) {
        if (objectType != null) {
            String scopedKey = objectType.getName() + "|" + type.getName();
            if (boundProperties.containsKey(scopedKey)) {
                return boundFields.computeIfAbsent(scopedKey, this::computeBoundFields);
            }
        }
        String fallbackKey = type.getName();
        return boundProperties.containsKey(fallbackKey)
                ? boundFields.computeIfAbsent(fallbackKey, this::computeBoundFields)
                : Map.of();
    }

    private Map<String, String> computeBoundFields(String ownerKey) {
        Map<String, String> fields = new HashMap<>();
        Set<String> ambiguous = new HashSet<>();
        boundProperties.getOrDefault(ownerKey, Map.of()).forEach((field, property) -> {
            if (fields.putIfAbsent(property, field) != null) {
                ambiguous.add(property);
            }
        });
        fields.keySet().removeAll(ambiguous);
        return Map.copyOf(fields);
    }

    private static Argument<?> resolveArgument(Argument<?> argument, Map<String, Argument<?>> typeVariables) {
        if (typeVariables.isEmpty()) {
            return argument;
        }
        if (argument instanceof WildcardArgument<?> wildcard) {
            // also a placeholder, of the type parameter that the wildcard is given for, such as the E of List
            return resolveWildcard(wildcard, typeVariables);
        }
        if (argument instanceof GenericPlaceholder<?> placeholder) {
            Argument<?> bound = typeVariables.get(placeholder.getVariableName());
            if (bound != null) {
                return bindVariable(argument, bound);
            }
        } else if (argument.isTypeVariable()) {
            Argument<?> bound = typeVariables.get(argument.getName());
            if (bound != null) {
                return bindVariable(argument, bound);
            }
        }
        Argument<?>[] typeArgs = argument.getTypeParameters();
        if (typeArgs.length == 0) {
            return argument;
        }
        boolean changed = false;
        Argument<?>[] resolved = new Argument<?>[typeArgs.length];
        for (int i = 0; i < typeArgs.length; i++) {
            resolved[i] = resolveArgument(typeArgs[i], typeVariables);
            if (resolved[i] != typeArgs[i]) {
                changed = true;
            }
        }
        return changed ? Argument.of(argument.getType(), argument.getName(), argument.getAnnotationMetadata(), resolved) : argument;
    }

    /**
     * @return the type that a value of a wildcard is converted to: what the {@code T} of
     * {@code ? extends T} or {@code ? super T} stands for, or the wildcard itself, which has the type of
     * its bound, if the bound has no type variable
     */
    private static Argument<?> resolveWildcard(WildcardArgument<?> wildcard, Map<String, Argument<?>> typeVariables) {
        Argument<?> bound = (wildcard.hasLowerBound() ? wildcard.getLowerBounds() : wildcard.getUpperBounds()).get(0);
        Argument<?> resolved = resolveArgument(bound, typeVariables);
        return resolved == bound ? wildcard : resolved;
    }

    /**
     * @param argument a type variable, such as {@code T}, or an array of one, such as {@code T[]}
     * @param bound    the type that the variable stands for
     * @return that type, or the array of it, of as many dimensions as the argument has
     */
    private static Argument<?> bindVariable(Argument<?> argument, Argument<?> bound) {
        if (argument.getType().isArray()) {
            return arrayOfVariable(argument, argument.getType(), bound);
        }
        AnnotationMetadata argMetadata = argument.getAnnotationMetadata();
        if (argMetadata.isEmpty()) {
            return bound;
        }
        AnnotationMetadata boundMetadata = bound.getAnnotationMetadata();
        AnnotationMetadata merged = boundMetadata.isEmpty()
                ? argMetadata
                : new AnnotationMetadataHierarchy(argMetadata, boundMetadata);
        Argument<?> annotated = Argument.of(bound.getType(), bound.getName(), merged, bound.getTypeParameters());
        return bound instanceof ErasedArray array ? new ErasedArray(annotated, array.getType(), array.component) : annotated;
    }

    private static Argument<?> arrayOfVariable(Argument<?> argument, Class<?> erased, Argument<?> bound) {
        Class<?> erasedComponent = erased.getComponentType();
        Argument<?> component = erasedComponent.isArray() ? arrayOfVariable(argument, erasedComponent, bound) : bound;
        // a native image has no class, but null, for an array that none of its code uses, and so none
        // that could tell the erased array from it
        Class<?> type = component instanceof ErasedArray ? null : component.getType().arrayType();
        return type == null ? new ErasedArray(argument, erased, component)
                : Argument.of(type, argument.getName(), argument.getAnnotationMetadata(), component.getTypeParameters());
    }

    private static @Nullable Object omittedConstructorValue(Argument<?> argument) {
        Class<?> type = argument.getType();
        if (type == InputValue.class) {
            return InputValue.omitted();
        }
        if (type == Optional.class) {
            return Optional.empty();
        }
        if (type == OptionalInt.class) {
            return OptionalInt.empty();
        }
        if (type == OptionalLong.class) {
            return OptionalLong.empty();
        }
        if (type == OptionalDouble.class) {
            return OptionalDouble.empty();
        }
        if (type.isPrimitive()) {
            return defaultPrimitiveValue(type);
        }
        return null;
    }

    private static Object defaultPrimitiveValue(Class<?> primitive) {
        if (primitive == boolean.class) {
            return Boolean.FALSE;
        }
        if (primitive == int.class) {
            return 0;
        }
        if (primitive == long.class) {
            return 0L;
        }
        if (primitive == double.class) {
            return 0.0d;
        }
        if (primitive == float.class) {
            return 0.0f;
        }
        if (primitive == short.class) {
            return (short) 0;
        }
        if (primitive == byte.class) {
            return (byte) 0;
        }
        if (primitive == char.class) {
            return '\0';
        }
        return 0;
    }

    /**
     * The input field that sets a constructor parameter or property: the one the annotation
     * processor bound it to, else the one its introspection names, unless the processor bound
     * that field to another.
     *
     * @param bound              the input field of each constructor parameter or property the processor bound, by its Java name
     * @param annotationMetadata the annotation metadata of the constructor parameter or property
     * @param name               its Java name
     * @return the name of its input field, or {@code null} if no field sets it
     */
    private static @Nullable String fieldName(Map<String, String> bound, AnnotationMetadata annotationMetadata, String name) {
        String field = bound.get(name);
        if (field != null) {
            return field;
        }
        field = graphQLName(annotationMetadata, name);
        return bound.containsValue(field) ? null : field;
    }

    /**
     * @param annotationMetadata the annotation metadata of a property or parameter
     * @param name               its Java name
     * @return its GraphQL name
     */
    static String graphQLName(AnnotationMetadata annotationMetadata, String name) {
        return annotationMetadata.stringValue(GraphQLName.class).filter(s -> !s.isEmpty()).orElse(name);
    }

    /**
     * @param annotationMetadata the annotation metadata of a property or constructor parameter of an input class
     * @param name               its Java name
     * @return its name as a field of the input type: {@code @GraphQLName(input = ...)}, or else its GraphQL name
     */
    static String inputName(AnnotationMetadata annotationMetadata, String name) {
        return annotationMetadata.stringValue(GraphQLName.class, INPUT).filter(s -> !s.isEmpty())
                .orElseGet(() -> graphQLName(annotationMetadata, name));
    }

    /**
     * @return the name of a constructor argument as a field of the input type: by its own
     * {@code @GraphQLName}, or else as the property of the same name is named in the input type, as the
     * annotation processor names it
     */
    private static String constructorInputName(BeanIntrospection<?> introspection, Argument<?> argument) {
        AnnotationMetadata metadata = argument.getAnnotationMetadata();
        boolean named = metadata.stringValue(GraphQLName.class).filter(s -> !s.isEmpty()).isPresent()
                || metadata.stringValue(GraphQLName.class, INPUT).filter(s -> !s.isEmpty()).isPresent();
        if (named) {
            return inputName(metadata, argument.getName());
        }
        return introspection.getProperty(argument.getName())
                .map(property -> inputName(property.getAnnotationMetadata(), property.getName()))
                .orElse(argument.getName());
    }

    /**
     * @return whether {@code @GraphQLIgnore} leaves the property out of the input type
     */
    private static boolean isIgnored(AnnotationMetadata annotationMetadata) {
        return annotationMetadata.hasAnnotation(GraphQLIgnore.class)
                && annotationMetadata.booleanValue(GraphQLIgnore.class, INPUT).orElse(true);
    }

    private static Argument<?> typeArgument(Argument<?> argument) {
        return argument.getFirstTypeVariable().orElse(Argument.OBJECT_ARGUMENT);
    }

    /**
     * A value that cannot be converted to the type it binds to, and where it is within the
     * argument. It records no stack trace: it is thrown for invalid input from a client.
     */
    private static final class InvalidInputException extends RuntimeException {

        private final String expectedType;
        private final String expectedTypeName;
        private final @Nullable String detail;
        private final Deque<String> path = new ArrayDeque<>();

        private InvalidInputException(Argument<?> target, RuntimeException cause) {
            this(target, cause, null);
        }

        /**
         * @param detail what the value fails, for the client, instead of the type expected
         */
        private InvalidInputException(Argument<?> target, RuntimeException cause, @Nullable String detail) {
            super(cause.getMessage(), cause, false, false);
            this.expectedType = target.getType().getSimpleName();
            this.expectedTypeName = target.getTypeName();
            this.detail = detail;
        }

        private InvalidInputException at(String segment) {
            path.addFirst(segment);
            return this;
        }

        private RuntimeException failure() {
            return (RuntimeException) getCause();
        }

        private GraphqlErrorException toGraphQLError(String argument) {
            StringBuilder location = new StringBuilder(argument);
            path.forEach(location::append);
            if (LOG.isDebugEnabled()) {
                LOG.debug("The value of {} cannot be converted to {}: {}", location, expectedTypeName, getMessage());
            }
            return GraphqlErrorException.newErrorException()
                    .message("Invalid value for " + location + ": " + (detail != null ? detail : "expected " + expectedType))
                    .errorClassification(GraphQLErrorType.BAD_REQUEST)
                    .extensions(Map.of("argument", location.toString(), "expectedType", expectedType))
                    // the conversion error, such as a DateTimeParseException, which an exception
                    // resolver may report instead
                    .cause(failure())
                    .build();
        }
    }

    private record ConstructorArgPlan(Argument<?> argument, String graphQLName, boolean ignored, boolean nullTakesDefault) {

        /**
         * @param bound the input field of each constructor parameter or property the processor bound, by its Java name
         * @return the input field that sets the parameter, or {@code null} if none does
         */
        private @Nullable String inputField(Map<String, String> bound) {
            if (ignored) {
                return null;
            }
            return bound.isEmpty() ? graphQLName : fieldName(bound, argument.getAnnotationMetadata(), argument.getName());
        }
    }

    private record PropertyPlan<T>(BeanProperty<T, Object> property, Argument<?> argument, String graphQLName, boolean nullTakesDefault) {

        /**
         * @param bound the input field of each constructor parameter or property the processor bound, by its Java name
         * @return the input field that sets the property, or {@code null} if none does
         */
        private @Nullable String inputField(Map<String, String> bound) {
            return bound.isEmpty() ? graphQLName : fieldName(bound, property.getAnnotationMetadata(), property.getName());
        }
    }

    private static final class InputPlan<T> {
        private final BeanIntrospection<T> introspection;
        private final ConstructorArgPlan[] constructorArguments;
        private final List<PropertyPlan<T>> writableProperties;
        private final @Nullable KotlinDefaultConstructor<T> kotlinDefaultConstructor;

        private InputPlan(BeanIntrospection<T> introspection,
                          ConstructorArgPlan[] constructorArguments,
                          List<PropertyPlan<T>> writableProperties,
                          @Nullable KotlinDefaultConstructor<T> kotlinDefaultConstructor) {
            this.introspection = introspection;
            this.constructorArguments = constructorArguments;
            this.writableProperties = writableProperties;
            this.kotlinDefaultConstructor = kotlinDefaultConstructor;
        }

        private static <T> InputPlan<T> of(Class<T> type) {
            BeanIntrospection<T> introspection = BeanIntrospector.SHARED.findIntrospection(type)
                    .orElseThrow(() -> new IllegalStateException("The input type " + type.getName()
                            + " has no bean introspection. Annotate it with @Introspected or @Serdeable"));
            Argument<?>[] rawArgs = introspection.getConstructorArguments();
            ConstructorArgPlan[] ctorPlans = new ConstructorArgPlan[rawArgs.length];
            Set<String> constructed = HashSet.newHashSet(rawArgs.length);
            for (int i = 0; i < rawArgs.length; i++) {
                Argument<?> arg = rawArgs[i];
                constructed.add(arg.getName());
                BeanProperty<T, Object> argProperty = introspection.getProperty(arg.getName()).orElse(null);
                boolean ignored = isIgnored(arg.getAnnotationMetadata())
                        || argProperty != null && isIgnored(argProperty.getAnnotationMetadata());
                // KSP gives a parameter with a default argument as nullable, but not its property
                boolean nullTakesDefault = nullTakesDefault(type, arg)
                        || argProperty != null && nullTakesDefault(type, argProperty.asArgument());
                ctorPlans[i] = new ConstructorArgPlan(FormattedValues.inputArgument(arg), constructorInputName(introspection, arg), ignored, nullTakesDefault);
            }
            List<PropertyPlan<T>> props = new ArrayList<>();
            for (BeanProperty<T, Object> property : introspection.getBeanProperties()) {
                if (!property.isReadOnly() && !constructed.contains(property.getName()) && !isIgnored(property.getAnnotationMetadata())) {
                    props.add(new PropertyPlan<>(property, FormattedValues.inputArgument(property.asArgument()),
                            inputName(property.getAnnotationMetadata(), property.getName()),
                            nullTakesDefault(type, property.asArgument())));
                }
            }
            return new InputPlan<>(introspection, ctorPlans, List.copyOf(props), KotlinDefaultConstructor.find(type, rawArgs));
        }

        private int @Nullable [] newMasks() {
            return kotlinDefaultConstructor == null ? null : kotlinDefaultConstructor.newMasks();
        }

        private T instantiate(Object[] arguments, int @Nullable [] masks) {
            // The synthetic constructor of a Kotlin class applies the defaults of the omitted fields, and
            // only those: an introspection that KSP generates applies the default of a parameter whose
            // argument is null, even when the input sets the field to null explicitly
            if (kotlinDefaultConstructor != null && masks != null) {
                return kotlinDefaultConstructor.instantiate(arguments, masks);
            }
            return introspection.instantiate(false, arguments);
        }
    }

    /**
     * An array of a type variable that has the class the variable erases to, such as {@code Object[]},
     * and elements of the type that the variable stands for.
     */
    private static final class ErasedArray extends DefaultArgument<Object> {

        private final Argument<?> component;

        @SuppressWarnings("unchecked")
        ErasedArray(Argument<?> argument, Class<?> erased, Argument<?> component) {
            super((Class<Object>) erased, argument.getName(), argument.getAnnotationMetadata());
            this.component = component;
        }

        @Override
        public Argument<?> componentType() {
            return component;
        }
    }
}
