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
import io.micronaut.graphql.binding.GraphQLScalarProvider;
import jakarta.inject.Singleton;

import java.util.Collection;
import java.util.List;
import java.util.Locale;

/**
 * Provides the scalar of {@link Shelf.Mark}, as {@code "B7"}, named after its class.
 */
@Singleton
public class ShelfMarkScalar implements GraphQLScalarProvider {

    @Override
    public Collection<GraphQLScalarType> getScalars() {
        return List.of(GraphQLScalarType.newScalar().name(Shelf.Mark.class.getSimpleName()).coercing(new Coercing<Shelf.Mark, String>() {
            @Override
            public String serialize(Object value, GraphQLContext context, Locale locale) {
                if (value instanceof Shelf.Mark mark) {
                    return mark.aisle() + mark.number();
                }
                throw new CoercingSerializeException("Not a shelf mark: " + value);
            }

            @Override
            public Shelf.Mark parseValue(Object input, GraphQLContext context, Locale locale) {
                if (input instanceof String text) {
                    return parse(text);
                }
                throw new CoercingParseValueException("Not a shelf mark: " + input);
            }

            @Override
            public Shelf.Mark parseLiteral(Value<?> input, CoercedVariables variables, GraphQLContext context, Locale locale) {
                if (input instanceof StringValue text) {
                    return parse(text.getValue());
                }
                throw new CoercingParseLiteralException("Not a shelf mark: " + input);
            }
        }).build());
    }

    private static Shelf.Mark parse(String text) {
        return new Shelf.Mark(text.substring(0, 1), Integer.parseInt(text.substring(1)));
    }
}
