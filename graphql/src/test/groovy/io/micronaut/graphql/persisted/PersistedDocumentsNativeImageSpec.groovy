/*
 * Copyright 2017-2026 original authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.micronaut.graphql.persisted

import io.micronaut.json.JsonMapper
import spock.lang.Specification

import java.nio.file.Files
import java.nio.file.Path
import java.util.regex.Pattern

/**
 * The resources a native image includes, which a manifest on the classpath must be one of.
 */
class PersistedDocumentsNativeImageSpec extends Specification {

    static final String RESOURCE_CONFIG = "META-INF/native-image/io.micronaut.graphql/micronaut-graphql/resource-config.json"
    static final Path GUIDE = Path.of("..", "src", "main", "docs", "guide", "configuration", "persisted-documents.adoc")

    void "the native image includes the manifest at #path"() {
        expect:
        included(path)

        where:
        path << [
                PersistedDocumentsConfiguration.DEFAULT_MANIFEST - "classpath:",
                "graphql/persisted-documents.json",
                "graphql/clients/web.json",
                "META-INF/graphql/clients/web.json"
        ]
    }

    void "the native image includes every classpath manifest that the guide configures"() {
        given:
        def paths = (Files.readString(GUIDE) =~ /classpath:(\S+\.json)/).collect { it[1] } as Set<String>

        expect:
        !paths.isEmpty()
        paths.every { included(it) }
    }

    void "the native image does not include every JSON file"() {
        expect:
        !included("application.json")
        !included("com/example/persisted-documents.json")
    }

    /**
     * GraalVM includes a resource whose whole path matches a pattern.
     */
    private boolean included(String path) {
        InputStream config = getClass().classLoader.getResourceAsStream(RESOURCE_CONFIG)
        assert config != null
        Map json = config.withCloseable { JsonMapper.createDefault().readValue(it.readAllBytes(), Map) }
        return json.resources.includes.any { Pattern.compile(it.pattern as String).matcher(path).matches() }
    }
}
