// tag::imports[]
import { ExtendedScalars } from "java:graphql.scalars";
import { RuntimeWiring } from "java:graphql.schema.idl";
import { RuntimeWiringConfigurer } from "java:io.micronaut.graphql.binding";
import { Singleton } from "java:jakarta.inject";
// end::imports[]

// tag::clazz[]
@Singleton
export class ScalarsConfigurer implements RuntimeWiringConfigurer.Required {

    configure(builder: RuntimeWiring.Builder): void {
        builder.scalar(ExtendedScalars.Url);
    }
}
// end::clazz[]
