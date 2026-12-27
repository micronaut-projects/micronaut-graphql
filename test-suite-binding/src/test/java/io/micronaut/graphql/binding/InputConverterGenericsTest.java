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

import io.micronaut.core.annotation.Introspected;
import io.micronaut.core.convert.ConversionService;
import io.micronaut.core.type.Argument;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class InputConverterGenericsTest {

    @Test
    @SuppressWarnings("unchecked")
    void bindsGenericRecordAndBeanInputs() {
        InputConverter converter = new InputConverter(ConversionService.SHARED);
        Argument<?> arg = Argument.of(GenericBox.class, Integer.class);

        GenericBox<Integer> converted = (GenericBox<Integer>) converter.convert(Map.of("value", "42"), arg);
        GenericBox<Integer> empty = (GenericBox<Integer>) converter.convert(Map.of(), arg);

        assertEquals(Integer.valueOf(42), converted.value());
        assertNull(empty.value());
    }

    @Test
    void bindsArraysOfGenericTypes() {
        InputConverter converter = new InputConverter(ConversionService.SHARED);

        GenericArrays converted = (GenericArrays) converter.convert(
                Map.of("optionals", List.of("1"), "lists", List.of(List.of("2", "3"))), Argument.of(GenericArrays.class));

        assertEquals(List.of(Optional.of(1L)), List.of(converted.optionals()));
        assertEquals(List.of(List.of(2L, 3L)), List.of(converted.lists()));
    }

    @Test
    void bindsArraysOfATypeVariableOfAConstructor() {
        assertArrayEquals(new Long[] {1L, 2L}, constructed("values", List.of("1", "2")).values());
        assertArrayEquals(new Long[] {1L, null}, constructed("values", Arrays.asList("1", null)).values());
        assertArrayEquals(new Long[][] {{1L, 2L}, {}}, constructed("rows", List.of(List.of("1", "2"), List.of())).rows());
        assertEquals(List.of(List.of(1L, 2L)), List.of(constructed("lists", List.of(List.of("1", "2"))).lists()));
        List<Long[]> arrays = constructed("arrays", List.of(List.of("1", "2"))).arrays();
        assertEquals(1, arrays.size());
        assertArrayEquals(new Long[] {1L, 2L}, arrays.get(0));
    }

    @Test
    void bindsArraysOfATypeVariableOfAProperty() {
        assertArrayEquals(new Long[] {1L, 2L}, set("values", List.of("1", "2")).getValues());
        assertArrayEquals(new Long[][] {{1L, 2L}, {}}, set("rows", List.of(List.of("1", "2"), List.of())).getRows());
        assertEquals(List.of(List.of(1L, 2L)), List.of(set("lists", List.of(List.of("1", "2"))).getLists()));
    }

    @Test
    void bindsArraysOfATypeVariableOfAGenericType() {
        ArrayBox<List<Long>> lists = boxes("lists", List.of(List.of("1"), List.of("2", "3"))).lists();

        assertEquals(List.of(List.of(1L), List.of(2L, 3L)), List.of(lists.values()));
    }

    @Test
    void bindsArraysOfATypeVariableWhoseArrayNoCodeUses() {
        // a native image has no class for Unused[] or Unused[][]
        ArrayBox<?> box = (ArrayBox<?>) new InputConverter(ConversionService.SHARED).convert(
                Map.of("values", List.of(Map.of("id", "1")), "rows", List.of(List.of(Map.of("id", "2")), List.of()), "arrays", List.of(List.of(Map.of("id", "3")))),
                Argument.of(ArrayBox.class, Unused.class));

        assertArrayEquals(new Object[] {new Unused(1L)}, box.values());
        assertArrayEquals(new Object[][] {{new Unused(2L)}, {}}, box.rows());
        assertArrayEquals(new Object[] {new Unused(3L)}, box.arrays().get(0));
    }

    @Test
    void bindsArraysThatAreOnlyRead() {
        OnlyRead converted = (OnlyRead) new InputConverter(ConversionService.SHARED).convert(
                Map.of("box", Map.of("values", List.of(Map.of("id", "1"))), "items", List.of(Map.of("id", "2"))), Argument.of(OnlyRead.class));
        Variable[] values = converted.box().values();

        assertEquals(1L, values[0].id());
        assertEquals(2L, converted.items()[0].id());
    }

    @Test
    void bindsArraysOfATypeVariableWithABound() {
        assertArrayEquals(new Long[] {1L, 2L}, boxes("bounded", List.of("1", "2")).bounded().values());
    }

    @Test
    void bindsArraysOfATypeVariableOfAWildcard() {
        assertArrayEquals(new Object[] {"a", 1}, boxes("any", List.of("a", 1)).any().values());
        assertArrayEquals(new Number[] {1, 2.5}, boxes("numbers", List.of(1, 2.5)).numbers().values());
    }

    @Test
    void bindsTheElementsOfAWildcardThatATypeVariableBounds() {
        WildcardBox<?> box = wildcards(Map.of("upper", List.of("1"), "lower", List.of("2"), "rows", List.of(List.of("3")), "arrays", List.of(List.of("4"))),
                Argument.of(WildcardBox.class, Long.class));

        assertEquals(List.of(1L), box.upper());
        assertEquals(List.of(2L), box.lower());
        assertEquals(List.of(List.of(3L)), box.rows());
        assertArrayEquals(new Long[] {4L}, (Object[]) box.arrays().get(0));
    }

    @Test
    void bindsAnInputTypeThatATypeVariableOfAWildcardStandsFor() {
        InputWildcards wildcards = (InputWildcards) new InputConverter(ConversionService.SHARED)
                .convert(Map.of("boxes", Map.of("upper", List.of(Map.of("value", "1")))), Argument.of(InputWildcards.class));

        assertEquals(List.of(new GenericBox<>(1L)), wildcards.boxes().upper());
    }

    @Test
    void keepsTheElementsOfAnUnboundedWildcard() {
        assertEquals(List.of("1", 2), wildcards(Map.of("any", List.of("1", 2)), Argument.of(WildcardBox.class, Long.class)).any());
    }

    @Test
    void doesNotTakeAWildcardForTheTypeVariableOfTheNameOfItsTypeParameter() {
        // the type parameter of List is named E too
        ElementBox<?, ?> box = (ElementBox<?, ?>) new InputConverter(ConversionService.SHARED)
                .convert(Map.of("values", List.of("1"), "any", List.of("2")), Argument.of(ElementBox.class, Boolean.class, Long.class));

        assertEquals(List.of(1L), box.values());
        assertEquals(List.of("2"), box.any());
    }

    @Test
    void bindsTheElementsOfAWildcardThatAClassBounds() {
        ClassWildcards wildcards = (ClassWildcards) new InputConverter(ConversionService.SHARED).convert(
                Map.of("units", List.of("DAYS"), "boxes", List.of(Map.of("value", "1")), "lower", List.of("2")), Argument.of(ClassWildcards.class));

        assertEquals(List.of(TimeUnit.DAYS), wildcards.units());
        assertEquals(List.of(new GenericBox<>(1L)), wildcards.boxes());
        assertEquals(List.of(2L), wildcards.lower());
    }

    private static WildcardBox<?> wildcards(Map<String, ?> values, Argument<?> type) {
        return (WildcardBox<?>) new InputConverter(ConversionService.SHARED).convert(values, type);
    }

    private static ArrayBoxes boxes(String box, List<?> values) {
        return (ArrayBoxes) new InputConverter(ConversionService.SHARED)
                .convert(Map.of(box, Map.of("values", values)), Argument.of(ArrayBoxes.class));
    }

    @SuppressWarnings("unchecked")
    private static ArrayBox<Long> constructed(String field, List<?> value) {
        return (ArrayBox<Long>) new InputConverter(ConversionService.SHARED).convert(Map.of(field, value), Argument.of(ArrayBox.class, Long.class));
    }

    @SuppressWarnings("unchecked")
    private static ArrayBean<Long> set(String field, List<?> value) {
        return (ArrayBean<Long>) new InputConverter(ConversionService.SHARED).convert(Map.of(field, value), Argument.of(ArrayBean.class, Long.class));
    }

    @Introspected
    record GenericBox<T>(@Nullable T value) {
    }

    @Introspected
    record WildcardBox<T>(@Nullable List<? extends T> upper, @Nullable List<? super T> lower, @Nullable List<? extends List<? extends T>> rows,
                          @Nullable List<? extends T[]> arrays, @Nullable List<?> any) {
    }

    @Introspected
    record InputWildcards(WildcardBox<GenericBox<Long>> boxes) {
    }

    @Introspected
    record ElementBox<E, T>(@Nullable E element, List<? extends T> values, List<?> any) {
    }

    @Introspected
    record ClassWildcards(List<? extends TimeUnit> units, List<? extends GenericBox<Long>> boxes, List<? super Long> lower) {
    }

    @Introspected
    record GenericArrays(Optional<Long>[] optionals, List<Long>[] lists) {
    }

    @Introspected
    record ArrayBox<T>(T @Nullable [] values, T @Nullable [][] rows, List<T> @Nullable [] lists, @Nullable List<T[]> arrays) {
    }

    @Introspected
    record Unused(Long id) {
    }

    @Introspected
    record Variable(Long id) {
    }

    @Introspected
    record Component(Long id) {
    }

    @Introspected
    record OnlyRead(ArrayBox<Variable> box, Component[] items) {
    }

    @Introspected
    record NumberBox<T extends Number>(T[] values) {
    }

    @Introspected
    record ArrayBoxes(@Nullable ArrayBox<List<Long>> lists, @Nullable NumberBox<Long> bounded,
                      @Nullable ArrayBox<?> any, @Nullable ArrayBox<? extends Number> numbers) {
    }

    @Introspected
    static class ArrayBean<T> {
        private T @Nullable [] values;
        private T @Nullable [][] rows;
        private List<T> @Nullable [] lists;

        public T @Nullable [] getValues() {
            return values;
        }

        public void setValues(T @Nullable [] values) {
            this.values = values;
        }

        public T @Nullable [][] getRows() {
            return rows;
        }

        public void setRows(T @Nullable [][] rows) {
            this.rows = rows;
        }

        public List<T> @Nullable [] getLists() {
            return lists;
        }

        public void setLists(List<T> @Nullable [] lists) {
            this.lists = lists;
        }
    }
}
