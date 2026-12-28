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
package io.micronaut.graphql.binding;

import org.graalvm.nativeimage.ImageSingletons;
import org.graalvm.nativeimage.MissingReflectionRegistrationError;

/**
 * What a native image that was built with the {@link AccessAnnotationsFeature} has: the members of
 * every type with an access annotation. It is only used in a native image, as the classes of GraalVM
 * are not there otherwise.
 */
final class ImageAccessAnnotations {

    /**
     * @throws LinkageError if the image was built without the feature, so that an access annotation
     *                      may be missing
     */
    static void check() {
        if (!ImageSingletons.contains(ImageAccessAnnotations.class)) {
            throw new LinkageError("the native image was built without the feature AccessAnnotationsFeature of Micronaut GraphQL");
        }
    }

    /**
     * @param error an error of the lookup of the members of a type
     * @return whether the type is not registered for reflection, so that it has no access annotation,
     * rather than one that names a missing class
     */
    static boolean isUnregistered(LinkageError error) {
        return error instanceof MissingReflectionRegistrationError;
    }
}
