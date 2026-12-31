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
package example.kotlin

import io.micronaut.core.annotation.Creator
import io.micronaut.core.annotation.Introspected
import jakarta.annotation.Nonnull
import jakarta.annotation.security.RolesAllowed

/**
 * An access annotation of an application, which can be given to a parameter.
 */
@RolesAllowed("ADMIN")
annotation class OnlyAdmins

/**
 * An annotation that has nothing to do with creators.
 */
annotation class Audited

@Introspected
class Chest @Creator constructor(val label: String, @param:OnlyAdmins val content: String)

/**
 * Created by its constructor: the method of its companion object is no creator.
 */
@Introspected
class Crate @Creator @Audited constructor(val label: String, @param:OnlyAdmins val content: String) {
    companion object {
        @Audited
        @Nonnull
        fun of(name: String, code: String) = Crate(name, code)
    }
}

/**
 * Created by the method of its companion object, which names the parameters otherwise.
 */
@Introspected
class Locker @Creator constructor(val label: String, @param:OnlyAdmins val content: String) {
    companion object {
        @Creator
        fun of(label: String, @OnlyAdmins code: String) = Locker(label, code)
    }
}

abstract class Packing<P> {
    @Creator
    open fun of(label: String, @OnlyAdmins code: P): Trunk = Trunk(label, code.toString())
}

/**
 * Created by the method that its companion object inherits, whose type parameter is the type of the
 * constructor.
 */
@Introspected
class Trunk @Creator constructor(val label: String, @param:OnlyAdmins val content: String) {
    companion object : Packing<String>()
}
