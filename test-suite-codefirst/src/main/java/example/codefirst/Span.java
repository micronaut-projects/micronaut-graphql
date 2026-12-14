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

import java.util.AbstractList;

/**
 * A span of a unit, which is a list of its two ends, mapped as a whole to the Span scalar. Its
 * unit is not one of its elements, so a copy of its elements would lose it.
 */
@GraphQLScalar("Span")
public final class Span extends AbstractList<Double> {

    private final double from;
    private final double to;
    private final String unit;

    /**
     * @param from the start
     * @param to   the end
     * @param unit the unit
     */
    public Span(double from, double to, String unit) {
        this.from = from;
        this.to = to;
        this.unit = unit;
    }

    /**
     * @return the length, in the unit
     */
    public double length() {
        return to - from;
    }

    /**
     * @return the unit
     */
    public String unit() {
        return unit;
    }

    @Override
    public Double get(int index) {
        return switch (index) {
            case 0 -> from;
            case 1 -> to;
            default -> throw new IndexOutOfBoundsException(index);
        };
    }

    @Override
    public int size() {
        return 2;
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof Span span && super.equals(span) && unit.equals(span.unit);
    }

    @Override
    public int hashCode() {
        return 31 * super.hashCode() + unit.hashCode();
    }
}
