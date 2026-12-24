// tag::imports[]
import { Introspected } from "java:io.micronaut.core.annotation";
import { NullMarked } from "java:org.jspecify.annotations";
// end::imports[]

// tag::clazz[]
/**
 * A published novel.
 *
 * <p>Novels are <em>immutable</em>.
 */
@Introspected
@NullMarked
export class Novel {
    constructor(
        /** the title, such as {@code "Dune"} */
        readonly title: string
    ) {
    }
}
// end::clazz[]
