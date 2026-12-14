/*
 * Copyright 2017-2020 original authors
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
package io.micronaut.graphql;

import graphql.execution.instrumentation.Instrumentation;
import io.micronaut.core.annotation.Internal;
import org.graalvm.nativeimage.hosted.Feature;
import org.graalvm.nativeimage.hosted.RuntimeReflection;

import java.lang.reflect.Method;

/**
 * Lets {@link GraphQLBeanCreatedEventListener#instrumentsDocumentAndVariables} look up, in a
 * native image, which class declares the {@code instrumentDocumentAndVariables} method of an
 * instrumentation: it registers that lookup for every {@link Instrumentation} class that the image
 * can reach. Without it, the lookup would fail, and the document cache would be off in a native
 * image whatever the instrumentation.
 *
 * @author Graeme Rocher
 * @since 6.0.0
 */
@Internal
public final class InstrumentationMetadataFeature implements Feature {

    @Override
    public String getDescription() {
        return "Registers the metadata that the GraphQL document cache looks up on instrumentations";
    }

    @Override
    public void beforeAnalysis(BeforeAnalysisAccess access) {
        access.registerSubtypeReachabilityHandler((duringAnalysis, type) -> register(type), Instrumentation.class);
    }

    private static void register(Class<?> type) {
        RuntimeReflection.register(type);
        RuntimeReflection.registerMethodLookup(type, GraphQLBeanCreatedEventListener.INSTRUMENT_DOCUMENT_AND_VARIABLES,
                GraphQLBeanCreatedEventListener.INSTRUMENT_DOCUMENT_AND_VARIABLES_PARAMETERS);
        Method method = GraphQLBeanCreatedEventListener.instrumentDocumentAndVariablesMethod(type);
        if (method != null) {
            RuntimeReflection.register(method.getDeclaringClass());
            RuntimeReflection.registerAsQueried(method);
        }
    }
}
