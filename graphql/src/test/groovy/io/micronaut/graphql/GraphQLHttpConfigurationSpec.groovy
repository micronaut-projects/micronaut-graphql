package io.micronaut.graphql

import io.micronaut.core.type.Argument
import io.micronaut.json.JsonMapper
import spock.lang.Shared
import spock.lang.Specification

/**
 * Checks the configuration reference of the HTTP endpoint, which is printed from the Javadoc of
 * the configuration properties as it is written.
 */
class GraphQLHttpConfigurationSpec extends Specification {

    @Shared
    Map<String, Map> properties = metadata()

    void "the configuration reference states the default of #name"() {
        given:
        String description = properties[name]?.get("description")

        expect:
        !description.contains("{@value")
        description.contains("Default " + actual + ".")

        where:
        name                                            | actual
        "graphql.http.partial-success-status"           | new GraphQLHttpConfiguration().partialSuccessStatus
        "graphql.http.batching.enabled"                 | new GraphQLHttpConfiguration().batching.enabled
        "graphql.http.batching.max-size"                | new GraphQLHttpConfiguration().batching.maxSize
        "graphql.http.multipart.enabled"                | new GraphQLHttpConfiguration().multipart.enabled
        "graphql.http.multipart.require-preflight-header" | new GraphQLHttpConfiguration().multipart.requirePreflightHeader
    }

    private static Map<String, Map> metadata() {
        Map<String, Map> properties = [:]
        GraphQLHttpConfigurationSpec.classLoader.getResources("META-INF/spring-configuration-metadata.json").each { URL url ->
            Map json = url.withInputStream { JsonMapper.createDefault().readValue(it.bytes, Argument.of(Map)) } as Map
            (json.get("properties") as List<Map>).each { Map property ->
                String name = property.get("name")
                if (name.startsWith(GraphQLHttpConfiguration.PREFIX + ".")) {
                    properties[name] = property
                }
            }
        }
        return properties
    }
}
