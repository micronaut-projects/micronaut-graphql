# tag::clazz[]
from micronaut.http.annotation import FilterMatcher


@FilterMatcher  # <1>
def Branch(target):
    return target
# end::clazz[]
