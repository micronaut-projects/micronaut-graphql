package io.micronaut.dev.graphql

import io.micronaut.context.ApplicationContext
import io.micronaut.context.env.DevelopmentMode
import io.micronaut.core.reflect.ClassUtils
import spock.lang.Specification

class DevelopmentWithoutRuntimeSpec extends Specification {

    void "the reloader exists in development mode without the development runtime on the classpath"() {
        expect: 'a launcher that has no runtime to compile with'
        !ClassUtils.isPresent('io.micronaut.dev.DevRuntime', getClass().classLoader)

        when:
        ApplicationContext context = ApplicationContext.run([(DevelopmentMode.PROPERTY): 'true'])

        then:
        context.containsBean(DevelopmentGraphQLReloader)
        !context.containsBean(SchemaCompiler)

        cleanup:
        context?.close()
    }
}
