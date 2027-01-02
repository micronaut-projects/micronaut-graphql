package io.micronaut.graphql.processor.library;

import io.micronaut.core.annotation.Introspected;
import jakarta.annotation.security.RolesAllowed;
import kotlin.Metadata;

import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;

/**
 * Stands for a Kotlin class of a library, with an annotation on its constructor property.
 */
@Introspected
@Metadata
public class KotlinAccount {

    private final String id;

    public KotlinAccount(@AdminOnly String id) {
        this.id = id;
    }

    public String getId() {
        return id;
    }

    @Retention(RetentionPolicy.RUNTIME)
    @RolesAllowed("ADMIN")
    @interface AdminOnly {
    }
}
