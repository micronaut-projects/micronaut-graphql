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
package io.micronaut.graphql.scalars;

import graphql.GraphQLContext;
import graphql.execution.CoercedVariables;
import graphql.language.Value;
import graphql.schema.Coercing;
import graphql.schema.GraphQLScalarType;
import io.micronaut.core.annotation.Internal;

import java.util.Locale;

/**
 * Converts as another coercing does, but keeps the server's value out of the error of an output,
 * which the client receives.
 *
 * @param expected what the scalar writes, for the error
 * @param delegate the coercing that converts
 * @param <I>      the Java type of an input
 * @param <O>      the Java type of an output
 */
@Internal
record OutputErrorCoercing<I, O>(String expected, Coercing<I, O> delegate) implements Coercing<I, O> {

    static GraphQLScalarType scalar(String expected, GraphQLScalarType scalar) {
        return scalar.transform(builder -> builder.coercing(new OutputErrorCoercing<>(expected, scalar.getCoercing())));
    }

    @Override
    @SuppressWarnings("java:S1166") // the message of the exception has the value
    public O serialize(Object value, GraphQLContext context, Locale locale) {
        try {
            return delegate.serialize(value, context, locale);
        } catch (RuntimeException e) {
            throw IsoCoercing.unwritable(expected, value);
        }
    }

    @Override
    public I parseValue(Object input, GraphQLContext context, Locale locale) {
        return delegate.parseValue(input, context, locale);
    }

    @Override
    public I parseLiteral(Value<?> input, CoercedVariables variables, GraphQLContext context, Locale locale) {
        return delegate.parseLiteral(input, variables, context, locale);
    }

    @Override
    @SuppressWarnings("java:S1166") // the message of the exception has the value
    public Value<?> valueToLiteral(Object input, GraphQLContext context, Locale locale) {
        try {
            return delegate.valueToLiteral(input, context, locale);
        } catch (RuntimeException e) {
            throw IsoCoercing.unwritable(expected, input);
        }
    }
}
