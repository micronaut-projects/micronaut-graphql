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
package io.micronaut.graphql;

import org.jspecify.annotations.Nullable;

import java.util.NoSuchElementException;
import java.util.Objects;

/**
 * A nullable argument or input field that tells an omitted value from an explicit {@code null}.
 *
 * <p>A mutation that updates only the fields a client sends declares them as
 * {@code InputValue<T>}: an omitted field leaves the value unchanged, while {@code null}
 * clears it. A declarative client takes the same type, as a parameter or as a property of an input
 * object, to leave out a variable or an input field, or to send an explicit {@code null}.</p>
 *
 * @param <T> the type of the value
 * @since 6.0.0
 */
public final class InputValue<T> {

    private static final InputValue<?> OMITTED = new InputValue<>(false, null);
    private static final InputValue<?> NULL = new InputValue<>(true, null);

    private final boolean present;
    private final @Nullable T value;

    private InputValue(boolean present, @Nullable T value) {
        this.present = present;
        this.value = value;
    }

    /**
     * @param value the value the client sent, possibly {@code null}
     * @param <T>   the type of the value
     * @return an input value that was sent
     */
    @SuppressWarnings("unchecked")
    public static <T> InputValue<T> of(@Nullable T value) {
        return value == null ? (InputValue<T>) NULL : new InputValue<>(true, value);
    }

    /**
     * @param <T> the type of the value
     * @return an input value that represents an explicit {@code null}
     * @since 6.0.0
     */
    @SuppressWarnings("unchecked")
    public static <T> InputValue<T> nullValue() {
        return (InputValue<T>) NULL;
    }

    /**
     * @param <T> the type of the value
     * @return an input value that was omitted
     */
    @SuppressWarnings("unchecked")
    public static <T> InputValue<T> omitted() {
        return (InputValue<T>) OMITTED;
    }

    /**
     * @return whether the client sent the value, {@code null} included
     */
    public boolean isPresent() {
        return present;
    }

    /**
     * @return whether the client omitted the value
     */
    public boolean isOmitted() {
        return !present;
    }

    /**
     * @return whether the client sent an explicit {@code null}
     */
    public boolean isNull() {
        return present && value == null;
    }

    /**
     * @return the value, {@code null} when the client sent {@code null}
     * @throws NoSuchElementException when the value was omitted
     */
    public @Nullable T get() {
        if (!present) {
            throw new NoSuchElementException("The value was omitted");
        }
        return value;
    }

    /**
     * @param other the value to return when this one was omitted
     * @return the value the client sent, or {@code other} when it was omitted
     */
    public @Nullable T orElse(@Nullable T other) {
        return present ? value : other;
    }

    @Override
    public boolean equals(@Nullable Object o) {
        return o instanceof InputValue<?> that && present == that.present && Objects.equals(value, that.value);
    }

    @Override
    public int hashCode() {
        return Objects.hash(present, value);
    }

    @Override
    public String toString() {
        return present ? "InputValue[" + value + "]" : "InputValue.omitted";
    }
}
