package example.micronaut;

import example.micronaut.EchoClient.Book;
import example.micronaut.EchoClient.BookPatch;
import example.micronaut.EchoClient.Chapter;
import example.micronaut.EchoClient.ChapterPatch;
import example.micronaut.PersonClient.Contact;
import example.micronaut.PersonClient.Person;
import example.micronaut.PersonClient.PlainPerson;
import io.micronaut.context.BeanContext;
import io.micronaut.graphql.InputValue;
import io.micronaut.graphql.client.interceptor.PreparedOperation;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The declarative client writes its requests and reads its responses with Jackson Databind.
 */
@MicronautTest
class GraphQLJacksonClientTest {

    @Inject
    BeanContext context;

    @Test
    void anOmittedVariableIsLeftOut(EchoClient client) {
        assertEquals("none", client.send(InputValue.omitted(), InputValue.omitted(), InputValue.omitted()));
    }

    @Test
    void anExplicitNullIsSent(EchoClient client) {
        assertEquals("""
            {"title":null,"count":null,"input":null}""",
            client.send(InputValue.nullValue(), InputValue.nullValue(), InputValue.nullValue()));
        // and so is an empty value, which the default inclusion, NON_EMPTY, leaves out elsewhere
        assertEquals("""
            {"title":""}""", client.send(InputValue.of(""), InputValue.omitted(), InputValue.omitted()));
    }

    @Test
    void anOmittedInputFieldIsLeftOut(EchoClient client) {
        BookPatch patch = new BookPatch(InputValue.omitted(), InputValue.of(List.of()),
            InputValue.of(List.of(new ChapterPatch(InputValue.nullValue(), InputValue.omitted()),
                new ChapterPatch(InputValue.omitted(), InputValue.of(12)))));
        assertEquals("""
            {"title":"Matter","count":3,"input":{"tags":[],"chapters":[{"title":null},{"pages":12}]}}""",
            client.send(InputValue.of("Matter"), InputValue.of(3), InputValue.of(patch)));
    }

    @Test
    void aResultIsReadIntoRecords(EchoClient client) {
        assertEquals(new Book("Matter", List.of(new Chapter("Factory", 12))), client.book());
    }

    @Test
    void theNamingStrategyOfMicronautSerializationDoesNotApply(PersonClient client) {
        assertEquals(new Person("Ann"), client.echo(new Person("Ann")));
    }

    @Test
    void aClassNeedsNoAnnotationOfMicronautSerialization(PersonClient client) {
        assertEquals(new PlainPerson("Ann"), client.echoPlain(new PlainPerson("Ann")));
    }

    @Test
    void aValueOfAnInterfaceIsReadByTheTypeNameThatTheProcessorAdds(ItemClient client) {
        assertEquals(new ItemClient.Book("Matter"), client.item());
    }

    @Test
    void aConcreteClassThatInheritsJsonTypeInfoIsReadByTheTypeNameToo(ItemClient client) {
        assertEquals(new ItemClient.Book("Matter"), client.book());
    }

    @Test
    void aClassMayHaveTheTypeNameThatTheProcessorAddsAsAProperty(ItemClient client) {
        assertEquals(new ItemClient.NamedBook("Book", "Matter"), client.namedBook());
    }

    @Test
    void theJsonTypeInfoOfAMapIsForItsValues(ItemClient client) {
        assertEquals(Map.of("first", new ItemClient.ListedBook("Matter")), client.library().shelf());
    }

    @Test
    void theTypeNameIsAddedBelowAPropertyThatANamingStrategyRenames(ItemClient client) {
        assertEquals(new ItemClient.Box(new ItemClient.Book("Matter")), client.box());
    }

    @Test
    void andUnderTheNameThatMicronautSerializationGivesIt() {
        assertEquals("{ box { __typename ... on Box { top_item: topItem { __typename title } } } }",
            context.getBeanDefinition(ItemClient.class).getRequiredMethod("snakeCaseBox").stringValue(PreparedOperation.class, "document").orElseThrow());
    }

    @Test
    void aOneOfInputHasOnlyTheFieldWithAValue(PersonClient client) {
        assertEquals("[phone]", client.contact(new Contact(null, "123")));
    }
}
