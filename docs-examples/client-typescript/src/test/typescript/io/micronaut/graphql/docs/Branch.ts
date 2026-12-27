// tag::clazz[]
import { FilterMatcher } from "java:io.micronaut.http.annotation";
import { annotation } from "micronaut";

export const Branch = annotation(FilterMatcher); // <1>
// end::clazz[]
