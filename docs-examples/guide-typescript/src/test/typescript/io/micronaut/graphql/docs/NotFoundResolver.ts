// tag::imports[]
import { ErrorType, GraphQLError } from "java:graphql";
import { GraphQLExceptionResolver } from "java:io.micronaut.graphql";
import { Singleton } from "java:jakarta.inject";
import { Throwable } from "java:java.lang";
import { BookNotFoundException } from "./BookNotFoundException";
// end::imports[]

// tag::clazz[]
@Singleton
export class NotFoundResolver implements GraphQLExceptionResolver.Required {

    resolve(exception: Throwable, error: GraphQLError): GraphQLError | null {
        if (exception instanceof BookNotFoundException) {
            return GraphQLError.newError()
                .message("No such book")
                .path(error.getPath())
                .locations(error.getLocations())
                .errorType(ErrorType.DataFetchingException)
                .build();
        }
        return null; // <1>
    }
}
// end::clazz[]
