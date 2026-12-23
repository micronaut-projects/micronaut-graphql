plugins {
    id("io.micronaut.build.internal.graphql.test-suite-serialization")
}

application {
    mainClass = "example.micronaut.Application"
}

dependencies {
    testAnnotationProcessor(projects.micronautGraphqlProcessor)
    testImplementation(projects.micronautGraphqlClient)
    testImplementation(mn.micronaut.jackson.databind)
}
