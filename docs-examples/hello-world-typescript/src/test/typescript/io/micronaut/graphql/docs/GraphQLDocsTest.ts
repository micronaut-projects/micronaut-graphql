import { HttpRequest } from "java:io.micronaut.http";
import { HttpClient } from "java:io.micronaut.http.client";
import { Client } from "java:io.micronaut.http.client.annotation";
import { MicronautTest } from "java:io.micronaut.test.extensions.junit5.annotation";
import { Inject } from "java:jakarta.inject";
import { Assertions, Test } from "java:org.junit.jupiter.api";

@MicronautTest
export class GraphQLDocsTest {

    @Inject
    @Client("/")
    private client!: HttpClient;

    @Test
    async graphQlWorksAsExpected(): Promise<void> {
        Assertions.assertEquals("Hello World!", await this.hello("query { hello }"));
    }

    @Test
    async graphQlTakesAnArgument(): Promise<void> {
        Assertions.assertEquals("Hello Micronaut!", await this.hello('query { hello(name: "Micronaut") }'));
    }

    private async hello(query: string): Promise<string> {
        const get = HttpRequest.GET("graphql");
        get.getParameters().add("query", query);

        return JSON.parse((await this.client.retrieve(get))!).data.hello;
    }
}
