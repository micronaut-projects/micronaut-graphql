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
package io.micronaut.graphql.generator.client;

import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Set;

/**
 * Immutable intermediate representation of generated GraphQL client sources, consumed by
 * {@link ClientEmitter} implementations.
 *
 * @param packageName      the target Java package name
 * @param serdeable        whether generated types should be annotated with {@code @Serdeable}
 * @param nullability      the nullability annotation mode
 * @param packageTypeNames the simple names of all top-level generated types in the package
 * @param operations       the lowered operation record models, sorted deterministically
 * @param inputs           the lowered input object record models, sorted deterministically
 * @param enums            the lowered enum models, sorted deterministically
 * @since 6.0.0
 */
public record ClientModel(
    String packageName,
    boolean serdeable,
    NullabilityMode nullability,
    Set<String> packageTypeNames,
    List<RecordModel> operations,
    List<RecordModel> inputs,
    List<EnumModel> enums
) {

    /**
     * Compact constructor enforcing immutability.
     */
    public ClientModel {
        packageTypeNames = Set.copyOf(packageTypeNames);
        operations = List.copyOf(operations);
        inputs = List.copyOf(inputs);
        enums = List.copyOf(enums);
    }

    /**
     * A lowered Java record representing an operation, nested selection set, variables record, or input object.
     *
     * @param name       the simple Java record name
     * @param javadoc    the raw Javadoc description text (unescaped)
     * @param components the record components in declaration order
     * @param constants  the {@code public static final String} constants on the record
     * @param nested     the nested record models declared inside this record
     * @param oneOf      whether this is a {@code @oneOf} input, which takes exactly one of its fields: for an emitter
     *                   that writes a factory per field rather than a constructor that takes them all
     * @param possibleTypes the object types that a selection on an interface or union can return, given the object types
     *                   around it, or those of fields of different object types that are selected with one key. The list
     *                   is empty if there is none and for any other record: for an emitter that writes a sealed interface
     *                   with a record per object type in place of this record, whose components are those of all of them
     */
    public record RecordModel(
        String name,
        String javadoc,
        List<ComponentModel> components,
        List<ConstantModel> constants,
        List<RecordModel> nested,
        boolean oneOf,
        List<PossibleTypeModel> possibleTypes
    ) {
        /**
         * Compact constructor enforcing immutability.
         */
        public RecordModel {
            components = List.copyOf(components);
            constants = List.copyOf(constants);
            nested = List.copyOf(nested);
            possibleTypes = List.copyOf(possibleTypes);
        }
    }

    /**
     * An object type that a selection on an interface or union, or on fields of different object types with one key, can
     * return. A response tells the types apart only if
     * the operation selects {@code __typename}, which the model does not add.
     *
     * @param javaName    a Java name for the type that no record around it or next to it has
     * @param graphQLName the GraphQL name of the object type, which is its {@code __typename}
     * @param components  the components of the merged record that an object of this type has, those of fragments on
     *                    its interfaces included. They are nullable only if the field of this object type is, a
     *                    directive can leave it out, or one of several selections with the same key does not have it.
     *                    The object types share the nested records of the merged record, where a field that only some
     *                    of them select is nullable. A scalar has the Java type that the field of this object type is
     *                    mapped to, also where the merged record has that of a mapping of the interface for all of
     *                    them, or else the type of the merged record. If different fields of this object type have the
     *                    key, it is {@code Object} unless their Java types are the same, and the description and the
     *                    deprecation reason are those of the first one selected. A scalar without a mapping is
     *                    {@code Object}, and reported only if the merged record reports it
     */
    public record PossibleTypeModel(
        String javaName,
        String graphQLName,
        List<ComponentModel> components
    ) {
        /**
         * Compact constructor enforcing immutability.
         */
        public PossibleTypeModel {
            components = List.copyOf(components);
        }
    }

    /**
     * A single component of a generated record.
     *
     * @param javaName    the escaped Java identifier of the component
     * @param graphQLName the original GraphQL field or variable name
     * @param type        the lowered type reference, including nullability
     * @param description the optional raw GraphQL description text
     * @param omitNull    whether a {@code null} is left out of the JSON of the record rather than written: for the
     *                    fields of a {@code @oneOf} input, which takes one field, and the nullable input fields that
     *                    have a default value, which an explicit {@code null} would replace
     * @param hasDefault  whether the input field or variable has a default value, also when it is non-null, such as
     *                    {@code Int! = 2}: for an emitter that lets the caller leave it out
     * @param deprecationReason the reason of the {@code @deprecated} directive of the field or input field, or
     *                    {@code null} if it is not deprecated: for an emitter that writes {@code @Deprecated}. In a
     *                    merged record it is that of the first fragment that selects the field
     */
    public record ComponentModel(
        String javaName,
        String graphQLName,
        TypeRef type,
        @Nullable String description,
        boolean omitNull,
        boolean hasDefault,
        @Nullable String deprecationReason
    ) {
    }

    /**
     * A {@code public static final String} constant emitted on an operation record.
     *
     * @param name    the constant field name
     * @param javadoc the raw Javadoc description text
     * @param value   the string value of the constant
     */
    public record ConstantModel(String name, String javadoc, String value) {
    }

    /**
     * A lowered GraphQL enum type.
     *
     * @param javaName    the escaped Java enum name
     * @param graphQLName the original GraphQL enum name
     * @param javadoc     the raw Javadoc description text
     * @param values      the enum constants in schema declaration order
     */
    public record EnumModel(
        String javaName,
        String graphQLName,
        String javadoc,
        List<EnumValueModel> values
    ) {
        /**
         * Compact constructor enforcing immutability.
         */
        public EnumModel {
            values = List.copyOf(values);
        }
    }

    /**
     * A single constant of a generated enum.
     *
     * @param javaName    the escaped Java constant identifier
     * @param graphQLName the original GraphQL enum value name
     * @param description the optional raw GraphQL description text
     * @param deprecationReason the reason of the {@code @deprecated} directive of the value, or {@code null} if it is
     *                    not deprecated: for an emitter that writes {@code @Deprecated}
     */
    public record EnumValueModel(
        String javaName,
        String graphQLName,
        @Nullable String description,
        @Nullable String deprecationReason
    ) {
    }

    /**
     * A lowered Java type reference with explicit nullability.
     */
    public sealed interface TypeRef permits TypeRef.Primitive, TypeRef.ClassRef, TypeRef.ListRef {

        /**
         * A non-null Java primitive type such as {@code long} or {@code int}.
         *
         * @param name the primitive keyword name
         */
        record Primitive(String name) implements TypeRef {
        }

        /**
         * A reference or nested class type.
         *
         * @param qualifiedName the fully qualified name (using {@code $} between nested types when {@code nested} is {@code true})
         * @param samePackage   whether the type is generated in {@link ClientModel#packageName()}
         * @param nested        whether the type is a nested record inside an operation record
         * @param nullable      whether the type usage is nullable
         */
        record ClassRef(String qualifiedName, boolean samePackage, boolean nested, boolean nullable) implements TypeRef {
        }

        /**
         * A {@code java.util.List} type with element nullability.
         *
         * @param element  the lowered element type reference
         * @param nullable whether the list reference itself is nullable
         */
        record ListRef(TypeRef element, boolean nullable) implements TypeRef {
        }
    }
}
