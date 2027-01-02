import { ErrorType, GraphqlErrorBuilder } from "java:graphql";
import { DataFetcherResult } from "java:graphql.execution";
import { GraphQLApi, Query, Subscription } from "java:io.micronaut.graphql.annotation";
import type { int } from "micronaut";
import { Book } from "./Book";
import { InvalidBookException } from "./InvalidBookException";

/**
 * The fields of the guide's pages on testing and errors.
 */
@GraphQLApi
export class TestingApi {

    @Query
    partial(): DataFetcherResult<string | null> {
        return DataFetcherResult.newResult<string | null>()
            .error(GraphqlErrorBuilder.newError()
                .message("partial failed")
                .errorType(ErrorType.DataFetchingException)
                .build())
            .build();
    }

    @Query
    invalidBook(): Book | null {
        throw new InvalidBookException(["The title is blank", "The pages are negative"]);
    }

    @Subscription
    async *ticks(): AsyncGenerator<int> {
        for (let tick = 1; tick <= 5; tick++) {
            yield tick;
        }
    }
}
