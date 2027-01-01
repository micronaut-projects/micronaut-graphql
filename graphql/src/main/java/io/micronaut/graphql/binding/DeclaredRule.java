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

import io.micronaut.context.annotation.AliasFor;
import org.jspecify.annotations.Nullable;

import java.lang.annotation.Annotation;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Stream;

/**
 * The access rule of annotations that are found by reflection, to compare it with one that an introspection
 * has: that one may be of another element than what it reads.
 */
final class DeclaredRule {

    private static final String VALUE = "value";

    private final Map<String, Set<String>> values = new HashMap<>();
    private final Set<Annotation> seen = new HashSet<>();

    private DeclaredRule() {
    }

    /**
     * @param annotations the annotations of an element
     * @return the rule that they set, directly or as annotations of an annotation of the application, or
     * {@code null} if they set none, or it is not known for sure, as more than one sets another
     */
    static @Nullable AccessRule of(Collection<? extends Annotation> annotations) {
        DeclaredRule rule = new DeclaredRule();
        return annotations.stream().allMatch(rule::add) ? AccessRule.of(rule.values) : null;
    }

    /**
     * @param member a member of an annotation
     * @return the annotations that it sets a member of, which the annotation counts as annotated with
     */
    static Stream<AliasFor> aliases(Method member) {
        return Arrays.stream(member.getAnnotationsByType(AliasFor.class))
                .filter(alias -> alias.annotation() != Annotation.class || !alias.annotationName().isEmpty());
    }

    /**
     * @return the name of the annotation that an alias is for
     */
    static String target(AliasFor alias) {
        return alias.annotation() == Annotation.class ? alias.annotationName() : alias.annotation().getName();
    }

    /**
     * @return whether it is known what the annotation sets
     */
    private boolean add(Annotation annotation) {
        Class<? extends Annotation> type = annotation.annotationType();
        if (PropertyAccess.access(type) == PropertyAccess.Access.NONE || !seen.add(annotation)) {
            return true;
        }
        if (AccessRule.ANNOTATIONS.contains(type.getName())) {
            return add(type.getName(), AccessRule.HAVE_VALUES.contains(type.getName()) ? values(value(annotation)) : Set.of());
        }
        Set<String> aliased = new HashSet<>();
        return addRepeated(annotation)
                && Arrays.stream(type.getDeclaredMethods()).allMatch(member -> addAliased(annotation, member, aliased))
                && Arrays.stream(type.getAnnotations()).filter(meta -> !aliased.contains(meta.annotationType().getName())).allMatch(this::add);
    }

    /**
     * Adds those that an annotation is the container of.
     */
    private boolean addRepeated(Annotation annotation) {
        return PropertyAccess.repeated(annotation.annotationType()) == null
                || value(annotation) instanceof Annotation[] several && Arrays.stream(several).allMatch(this::add);
    }

    /**
     * Adds what a member sets of access annotations, rather than of others, which say nothing about the access.
     *
     * @param aliased the names of those that it is set for, which an annotation of the annotation does not say then
     */
    private boolean addAliased(Annotation annotation, Method member, Set<String> aliased) {
        List<AliasFor> aliases = aliases(member)
                .filter(alias -> PropertyAccess.access(alias, annotation.annotationType()) != PropertyAccess.Access.NONE).toList();
        if (aliases.isEmpty()) {
            return true;
        }
        Object value = value(annotation, member);
        // nothing tells whether it has the default value or is set to it: then, such an annotation has to say the same
        if (!Objects.deepEquals(value, member.getDefaultValue())) {
            aliases.forEach(alias -> aliased.add(target(alias)));
        }
        return aliases.stream().allMatch(alias -> AccessRule.ANNOTATIONS.contains(target(alias))
                && (alias.member().isEmpty() ? member.getName() : alias.member()).equals(VALUE)
                && add(target(alias), values(value)));
    }

    private boolean add(String name, @Nullable Set<String> rules) {
        return rules != null && rules.equals(values.computeIfAbsent(name, _ -> rules));
    }

    /**
     * @return the value of the member {@code value}, or {@code null} if there is none
     */
    private static @Nullable Object value(Annotation annotation) {
        return Arrays.stream(annotation.annotationType().getDeclaredMethods()).filter(member -> VALUE.equals(member.getName()))
                .findFirst().map(member -> value(annotation, member)).orElse(null);
    }

    private static @Nullable Object value(Annotation annotation, Method member) {
        try {
            // the annotation may not be public
            return member.trySetAccessible() ? member.invoke(annotation) : null;
        } catch (IllegalAccessException | InvocationTargetException _) {
            return null;
        }
    }

    /**
     * @return the strings that the value of a member is, or {@code null} if it is another one
     */
    private static @Nullable Set<String> values(@Nullable Object value) {
        if (value instanceof String[] several) {
            return new LinkedHashSet<>(Arrays.asList(several));
        }
        return value instanceof String one ? Set.of(one) : null;
    }
}
