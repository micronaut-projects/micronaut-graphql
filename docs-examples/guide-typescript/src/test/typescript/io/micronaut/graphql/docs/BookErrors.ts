// tag::imports[]
import { ErrorType, GraphQLError } from "java:graphql";
import { DataFetchingEnvironment } from "java:graphql.schema";
import { Requires } from "java:io.micronaut.context.annotation";
import { GraphQLError as HandlesError } from "java:io.micronaut.graphql.annotation";
import { Singleton } from "java:jakarta.inject";
import { BookNotFoundException } from "./BookNotFoundException";
import { InvalidBookException } from "./InvalidBookException";
// end::imports[]

@Requires({ property: "spec.name", value: "BookErrorsTest" })
// tag::clazz[]
@Singleton
export class BookErrors {

    @HandlesError // <1>
    notFound(exception: BookNotFoundException, environment: DataFetchingEnvironment): GraphQLError {
        return GraphQLError.newError()
            .message(`No book ${environment.getArgument<string>("id")}`)
            .errorType(ErrorType.DataFetchingException)
            .build();
    }

    @HandlesError
    invalid(exception: InvalidBookException): GraphQLError[] { // <2>
        return exception.violations.map(violation => GraphQLError.newError().message(violation).build());
    }
}
// end::clazz[]
