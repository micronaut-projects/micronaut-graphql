package io.micronaut.graphql.docs

// tag::imports[]
import io.micronaut.core.annotation.Introspected
import org.jspecify.annotations.NonNull
// end::imports[]

// tag::clazz[]
/**
 * A published novel.
 *
 * Novels are <em>immutable</em>.
 *
 * @param title the title, such as `"Dune"`
 */
@Introspected
case class Novel(@NonNull title: String)
// end::clazz[]
