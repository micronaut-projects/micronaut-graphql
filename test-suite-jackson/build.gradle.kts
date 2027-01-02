plugins {
    id("io.micronaut.build.internal.graphql.test-suite-serialization")
}

application {
    mainClass = "example.micronaut.Application"
}

dependencies {
    // a client whose classes have the annotations of Micronaut Serialization, which is not there at runtime
    annotationProcessor(projects.micronautGraphqlProcessor)
    annotationProcessor(mnSerde.micronaut.serde.processor)
    compileOnly(mnSerde.micronaut.serde.api)
    implementation(projects.micronautGraphqlClient)
    implementation(mn.micronaut.jackson.databind)

    testAnnotationProcessor(projects.micronautGraphqlProcessor)
    testAnnotationProcessor(mnSerde.micronaut.serde.processor)
    testImplementation(projects.micronautGraphqlClient)
    testImplementation(mn.micronaut.jackson.databind)
}

tasks.withType<JavaCompile>().configureEach {
    // the processor reads the schemas of the clients from the project directory
    inputs.dir("src/main/resources/graphql-client")
}
