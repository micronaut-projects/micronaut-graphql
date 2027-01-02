# tag::imports[]
from contextlib import closing

from java.io import InputStream
from micronaut.graphql.annotation import GraphQLApi, Mutation
from micronaut.http import MediaType

from .UploadInput import UploadInput
# end::imports[]


# tag::clazz[]
@GraphQLApi
class UploadApi:
    # end::clazz[]
    """Stores the files of the example of multipart uploads."""

    def __init__(self) -> None:
        self._stored: dict[str, str] = {}

    # tag::clazz[]
    @Mutation
    def upload(self, input: UploadInput) -> bool:
        for upload in input.files:
            with closing(upload.getInputStream()) as content:
                self._store(upload.getFilename(), upload.getContentType().orElse(None), content)
        return True
    # end::clazz[]

    def stored(self) -> dict[str, str]:
        """Returns the content type and the content of each file stored, by file name."""
        return self._stored

    def _store(self, name: str, content_type: MediaType | None, content: InputStream) -> None:
        name_of_type = "" if content_type is None else content_type.getName()
        self._stored[name] = f"{name_of_type}:{bytes(content.readAllBytes()).decode('utf-8')}"
