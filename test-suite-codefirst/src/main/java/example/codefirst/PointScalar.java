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
package example.codefirst;

import graphql.GraphQLContext;
import graphql.execution.CoercedVariables;
import graphql.language.StringValue;
import graphql.language.Value;
import graphql.schema.Coercing;
import graphql.schema.CoercingParseLiteralException;
import graphql.schema.CoercingParseValueException;
import graphql.schema.CoercingSerializeException;
import graphql.schema.GraphQLScalarType;
import graphql.schema.idl.RuntimeWiring;
import io.micronaut.graphql.binding.RuntimeWiringConfigurer;
import jakarta.inject.Singleton;

import java.util.Locale;

/**
 * Wires the Point scalar, as {@code "latitude,longitude"}, and the Span scalar, as
 * {@code "from..to unit"}. Their coercers take and give whole {@link Coordinates} and
 * {@link Span}s, never their elements.
 */
@Singleton
public class PointScalar implements RuntimeWiringConfigurer {

    @Override
    public void configure(RuntimeWiring.Builder builder) {
        builder.scalar(GraphQLScalarType.newScalar().name("Point").coercing(new Coercing<Coordinates, String>() {
            @Override
            public String serialize(Object value, GraphQLContext context, Locale locale) {
                if (value instanceof Coordinates coordinates) {
                    return coordinates.latitude() + "," + coordinates.longitude();
                }
                throw new CoercingSerializeException("Not Coordinates: " + value);
            }

            @Override
            public Coordinates parseValue(Object input, GraphQLContext context, Locale locale) {
                if (input instanceof String text) {
                    return parse(text);
                }
                throw new CoercingParseValueException("Not a point: " + input);
            }

            @Override
            public Coordinates parseLiteral(Value<?> input, CoercedVariables variables, GraphQLContext context, Locale locale) {
                if (input instanceof StringValue text) {
                    return parse(text.getValue());
                }
                throw new CoercingParseLiteralException("Not a point: " + input);
            }
        }).build());
        builder.scalar(GraphQLScalarType.newScalar().name("Span").coercing(new Coercing<Span, String>() {
            @Override
            public String serialize(Object value, GraphQLContext context, Locale locale) {
                if (value instanceof Span span) {
                    return span.get(0) + ".." + span.get(1) + " " + span.unit();
                }
                throw new CoercingSerializeException("Not a Span: " + value);
            }

            @Override
            public Span parseValue(Object input, GraphQLContext context, Locale locale) {
                if (input instanceof String text) {
                    return parseSpan(text);
                }
                throw new CoercingParseValueException("Not a span: " + input);
            }

            @Override
            public Span parseLiteral(Value<?> input, CoercedVariables variables, GraphQLContext context, Locale locale) {
                if (input instanceof StringValue text) {
                    return parseSpan(text.getValue());
                }
                throw new CoercingParseLiteralException("Not a span: " + input);
            }
        }).build());
    }

    /**
     * A span as {@code "from..to unit"}, such as {@code "1..4 km"}.
     */
    private static Span parseSpan(String text) {
        String[] parts = text.strip().split(" ", 2);
        String[] ends = parts[0].split("\\.\\.", 2);
        return new Span(Double.parseDouble(ends[0]), Double.parseDouble(ends[1]), parts[1]);
    }

    private static Coordinates parse(String text) {
        String[] parts = text.split(",", 2);
        return new Coordinates(Double.parseDouble(parts[0].strip()), Double.parseDouble(parts[1].strip()));
    }
}
