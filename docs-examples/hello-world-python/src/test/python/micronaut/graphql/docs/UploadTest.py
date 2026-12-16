from typing import Annotated

from jakarta.inject import Inject
from micronaut.context.annotation import Property
from micronaut.http import HttpRequest, MediaType
from micronaut.http.client import HttpClient
from micronaut.http.client.annotation import Client
from micronaut.http.client.multipart import MultipartBody
from micronaut.test.extensions.junit5.annotation import MicronautTest
from org.junit.jupiter.api import Test

from .UploadFactory import UploadFactory


@MicronautTest
@Property(name="spec.name", value="UploadTest")
@Property(name="graphql.http.multipart.enabled", value="true")
class UploadTest:

    client: Annotated[HttpClient, Inject, Client("/")]
    uploads: Annotated[UploadFactory, Inject]

    @Test
    def test_a_multipart_request_uploads_a_file(self) -> None:
        body = (MultipartBody.builder()
                .addPart("operations", '{"query":"mutation ($input: UploadInput!) { upload(input: $input) }","variables":{"input":{"files":[null]}}}')
                .addPart("map", '{"0":["variables.input.files.0"]}')
                .addPart("0", "upload.txt", MediaType.TEXT_PLAIN_TYPE, "hello".encode("utf-8"))
                .build())

        response = self.client.toBlocking().retrieve(HttpRequest.POST("/graphql", body)
                                                     .contentType(MediaType.MULTIPART_FORM_DATA_TYPE)
                                                     .header("GraphQL-Require-Preflight", "true"))

        assert response == '{"data":{"upload":true}}', response
        assert self.uploads.stored().get("upload.txt") == "text/plain:hello", self.uploads.stored()
