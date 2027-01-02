# tag::imports[]
from dataclasses import dataclass

from micronaut.core.annotation import Introspected
from micronaut.http.multipart import CompletedFileUpload
# end::imports[]


# tag::clazz[]
@Introspected
@dataclass(frozen=True)
class UploadInput:
    files: list[CompletedFileUpload]
# end::clazz[]
