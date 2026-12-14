package io.micronaut.graphql.processor.library;

import io.micronaut.core.annotation.Introspected;

/**
 * Stands for an input class of a Kotlin library: compiled before the code that uses it, with the
 * {@code kotlin.Metadata} annotation that the Kotlin compiler puts on every class.
 */
@kotlin.Metadata(k = 1)
@Introspected
public final class KotlinShelf {

    private final String prefix;

    public KotlinShelf(String prefix) {
        this.prefix = prefix;
    }

    public String getPrefix() {
        return prefix;
    }
}
