// tag::clazz[]
import { DefaultHttpClientConfiguration } from "java:io.micronaut.http.client";
import { Singleton } from "java:jakarta.inject";
import { Duration } from "java:java.time";

@Singleton
export class BranchClientConfiguration extends DefaultHttpClientConfiguration {

    constructor() {
        super();
        this.setReadTimeout(Duration.ofSeconds(30));
    }
}
// end::clazz[]
