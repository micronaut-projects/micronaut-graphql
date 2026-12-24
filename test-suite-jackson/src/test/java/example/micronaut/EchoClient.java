package example.micronaut;

import io.micronaut.core.annotation.Introspected;
import io.micronaut.core.annotation.ReflectiveAccess;
import io.micronaut.graphql.InputValue;
import io.micronaut.graphql.client.annotation.GraphQLClient;
import io.micronaut.graphql.client.annotation.GraphQLOperation;

import java.util.List;

/**
 * A client of the echo service, which answers with the JSON of the variables it is sent. Its records
 * are open to reflection, by which Jackson Databind reads the components of a record.
 */
@GraphQLClient(value = "/", path = "/echo", schema = "")
interface EchoClient {

    @GraphQLOperation("query ($title: String, $count: Int = 10, $input: BookPatch) { value }")
    String send(InputValue<String> title, InputValue<Integer> count, InputValue<BookPatch> input);

    @GraphQLOperation("{ book { title chapters { title pages } } }")
    Book book();

    /**
     * An input object that tells the fields to leave as they are from those to clear.
     *
     * @param title    the title
     * @param tags     a list
     * @param chapters a list of input objects
     */
    @Introspected
    @ReflectiveAccess
    record BookPatch(InputValue<String> title, InputValue<List<String>> tags, InputValue<List<ChapterPatch>> chapters) {
    }

    /**
     * An input object in another one.
     *
     * @param title the title
     * @param pages the number of pages
     */
    @Introspected
    @ReflectiveAccess
    record ChapterPatch(InputValue<String> title, InputValue<Integer> pages) {
    }

    /**
     * A result.
     *
     * @param title    the title
     * @param chapters a list of other results
     */
    @Introspected
    @ReflectiveAccess
    record Book(String title, List<Chapter> chapters) {
    }

    /**
     * A result in another one.
     *
     * @param title the title
     * @param pages the number of pages
     */
    @Introspected
    @ReflectiveAccess
    record Chapter(String title, int pages) {
    }
}
