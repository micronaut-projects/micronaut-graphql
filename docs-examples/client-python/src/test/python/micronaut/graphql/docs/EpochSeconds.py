# tag::imports[]
from dataclasses import dataclass

from com.fasterxml.jackson.annotation import JsonCreator, JsonValue
from java.lang import Long
from java.time import Instant
from micronaut.serde.annotation import Serdeable
# end::imports[]


# tag::clazz[]
@Serdeable
@dataclass(frozen=True)
class EpochSeconds:
    instant: Instant

    @staticmethod
    @JsonCreator
    def of(seconds: Long) -> "EpochSeconds":  # <1>
        return EpochSeconds(Instant.ofEpochSecond(seconds))

    @JsonValue
    def seconds(self) -> Long:  # <2>
        return self.instant.getEpochSecond()
# end::clazz[]
