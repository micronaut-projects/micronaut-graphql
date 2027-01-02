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
package example.microprofile;

import io.micronaut.serde.annotation.Serdeable;
import org.eclipse.microprofile.graphql.DefaultValue;

import java.time.LocalDate;

/**
 * A sighting whose fields have the simple defaults of MicroProfile GraphQL, which Micronaut
 * GraphQL carries as {@code @Bindable(defaultValue = ...)}, so that Micronaut Serialization still
 * deserializes the class and gives a missing property the default value too.
 */
@Serdeable
public class Sighting {

    @DefaultValue("Gotham")
    private String city;
    @DefaultValue("3")
    private int heroes;
    @DefaultValue("FLIGHT")
    private Power power;
    @DefaultValue("2020-01-31")
    private LocalDate date;

    public String getCity() {
        return city;
    }

    public void setCity(String city) {
        this.city = city;
    }

    public int getHeroes() {
        return heroes;
    }

    public void setHeroes(int heroes) {
        this.heroes = heroes;
    }

    public Power getPower() {
        return power;
    }

    public void setPower(Power power) {
        this.power = power;
    }

    public LocalDate getDate() {
        return date;
    }

    public void setDate(LocalDate date) {
        this.date = date;
    }

    @Override
    public String toString() {
        return city + "|" + heroes + "|" + power + "|" + date;
    }
}
