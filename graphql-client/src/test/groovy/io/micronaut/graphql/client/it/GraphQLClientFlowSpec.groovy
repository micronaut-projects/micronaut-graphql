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
package io.micronaut.graphql.client.it

import io.micronaut.context.ApplicationContext
import io.micronaut.context.exceptions.ConfigurationException
import spock.lang.AutoCleanup
import spock.lang.Shared
import spock.lang.Specification

class GraphQLClientFlowSpec extends Specification {

    @Shared
    @AutoCleanup
    ApplicationContext context = ApplicationContext.run()

    void "a Flow without the Kotlin runtime fails with the name of the missing module"() {
        when:
        context.getBean(FlowClient).books()

        then:
        def e = thrown(ConfigurationException)
        e.message.contains("FlowClient.books returns a Kotlin Flow")
        e.message.contains("io.micronaut.kotlin:micronaut-kotlin-runtime")
    }
}
