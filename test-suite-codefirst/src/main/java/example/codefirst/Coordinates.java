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

import io.micronaut.graphql.annotation.GraphQLScalar;

import java.util.Iterator;
import java.util.List;

/**
 * A point, which iterates over its latitude and longitude, mapped as a whole to the Point
 * scalar.
 *
 * @param latitude  the latitude
 * @param longitude the longitude
 */
@GraphQLScalar("Point")
public record Coordinates(double latitude, double longitude) implements Iterable<Double> {

    @Override
    public Iterator<Double> iterator() {
        return List.of(latitude, longitude).iterator();
    }
}
