// tag::imports[]
import { ErrorType, GraphQLError } from "java:graphql";
import { Requires } from "java:io.micronaut.context.annotation";
import { GraphQLExceptionHandler } from "java:io.micronaut.graphql";
import { Singleton } from "java:jakarta.inject";
import { BookNotFoundException } from "./BookNotFoundException";
// end::imports[]

@Requires({ property: "spec.name", value: "BookNotFoundHandlerTest" })
// tag::clazz[]
@Singleton
export class BookNotFoundHandler implements GraphQLExceptionHandler.Required<BookNotFoundException> {

    handle(exception: BookNotFoundException, error: GraphQLError): GraphQLError {
        return GraphQLError.newError()
            .message(`No such book: ${exception.id}`)
            .errorType(ErrorType.DataFetchingException)
            .build(); // <1>
    }
}
// end::clazz[]
