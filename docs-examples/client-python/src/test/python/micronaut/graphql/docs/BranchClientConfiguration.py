# tag::clazz[]
from jakarta.inject import Singleton
from java.time import Duration
from micronaut.http.client import DefaultHttpClientConfiguration


@Singleton
class BranchClientConfiguration(DefaultHttpClientConfiguration):

    def __init__(self):
        self.setReadTimeout(Duration.ofSeconds(30))
# end::clazz[]
