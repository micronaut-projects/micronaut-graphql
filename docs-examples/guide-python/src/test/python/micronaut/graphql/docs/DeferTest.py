import json
from typing import Annotated

from jakarta.inject import Inject
from java.lang import String
from micronaut.context.annotation import Property
from micronaut.graphql.test import GraphQLTester
from micronaut.http import HttpHeaders, HttpRequest
from micronaut.http.client import HttpClient
from micronaut.http.client.annotation import Client
from micronaut.http.client.exceptions import HttpClientResponseException
from micronaut.test.extensions.junit5.annotation import MicronautTest
from org.junit.jupiter.api import Assertions, Test

QUERY = '{ book(id: "1") { title ... @defer(label: "author") { author { name } } } }'
DELIMITER = "\r\n---\r\n"
CLOSE_DELIMITER = "\r\n-----\r\n"
PART_HEADERS = "Content-Type: application/json; charset=utf-8\r\n\r\n"


@MicronautTest
@Property(name="graphql.execution.incremental.enabled", value="true")
class DeferTest:

    tester: Annotated[GraphQLTester, Inject]
    client: Annotated[HttpClient, Inject, Client("/")]

    @Test
    def test_a_deferred_fragment_is_delivered_after_the_initial_result(self) -> None:
        # tag::defer[]
        responses = (self.tester
                     .document('{ book(id: "1") { title ... @defer(label: "author") { author { name } } } }')
                     .executeIncremental()  # <1>
                     .take(2))
        responses[0].path("book.title").entity(String).isEqualTo("Excession")  # <2>
        payload = responses[1].toMap()  # <3>
        # end::defer[]
        assert payload.get("hasNext") is False, payload
        incremental = payload.get("incremental").get(0)
        assert list(incremental.get("path")) == ["book"], payload
        assert incremental.get("label") == "author", payload
        assert incremental.get("data").get("author").get("name") == "Iain M. Banks", payload

    @Test
    def test_an_http_client_that_accepts_multipart_mixed_receives_the_payloads_as_parts(self) -> None:
        response = self.client.toBlocking().exchange(
            HttpRequest.POST("/graphql", {"query": QUERY})
            .header(HttpHeaders.ACCEPT, "multipart/mixed;deferSpec=20220824, application/json"), String)
        body = str(response.body())
        assert response.header(HttpHeaders.CONTENT_TYPE) == 'multipart/mixed; boundary="-"; deferSpec=20220824'
        # the framing: a delimiter line before each part, and the close delimiter line after the last
        assert body.startswith(DELIMITER), body
        assert body.endswith(CLOSE_DELIMITER), body
        parts = body[len(DELIMITER):-len(CLOSE_DELIMITER)].split(DELIMITER)
        assert len(parts) == 2, body
        assert all(part.startswith(PART_HEADERS) for part in parts), body
        # the JSON of each part, as objects
        assert [json.loads(part[len(PART_HEADERS):]) for part in parts] == [
            {"data": {"book": {"title": "Excession"}}, "hasNext": True},
            {"incremental": [{"path": ["book"], "label": "author", "data": {"author": {"name": "Iain M. Banks"}}}],
             "hasNext": False},
        ], body

    @Test
    def test_an_http_client_that_does_not_accept_multipart_mixed_is_refused(self) -> None:
        request = HttpRequest.POST("/graphql", {"query": QUERY}).header(HttpHeaders.ACCEPT, "application/json")
        e = Assertions.assertThrows(HttpClientResponseException,
                                    lambda: self.client.toBlocking().exchange(request, String))
        assert e.code() == 406
