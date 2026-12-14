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
package example.observability;

import io.micronaut.context.annotation.Factory;
import io.micronaut.context.annotation.Prototype;
import io.micronaut.context.annotation.Requires;
import org.dataloader.DataLoaderRegistry;

/**
 * The example of the guide's observability section, which gives the executor the registry of
 * the current request.
 */
@Requires(property = "example.scheduled-registry", value = "true")
// tag::factory[]
@Factory
public class DataLoaderRegistryFactory {

    @Prototype // <5>
    DataLoaderRegistry registry(RequestDataLoaders loaders) {
        return loaders.registry();
    }
}
// end::factory[]
