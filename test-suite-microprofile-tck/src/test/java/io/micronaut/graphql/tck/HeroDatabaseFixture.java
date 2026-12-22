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
package io.micronaut.graphql.tck;

import io.micronaut.context.ApplicationContext;
import org.eclipse.microprofile.graphql.tck.apps.superhero.db.DuplicateSuperHeroException;
import org.eclipse.microprofile.graphql.tck.apps.superhero.db.HeroDatabase;
import org.eclipse.microprofile.graphql.tck.apps.superhero.model.SuperHero;
import org.testng.IInvokedMethod;
import org.testng.IInvokedMethodListener;
import org.testng.ITestResult;

import java.util.Optional;

/**
 * Restores Starlord after the execution test {@code removeHero}, which removes him and re-creates
 * him in its cleanup with a mutation whose dates have the formats of {@code @DateFormat}: Micronaut
 * GraphQL does not support it, so the mutation fails, and the tests that run after
 * {@code removeHero} would find no Starlord, or pass or fail by the order of the tests. The hero
 * is restored as the application loads him, unless the cleanup re-created him.
 */
public class HeroDatabaseFixture implements IInvokedMethodListener {

    private static final String EXECUTION_DATA = "org.eclipse.microprofile.graphql.tck.dynamic.execution.TestData";
    private static final String DEPLOYMENT = "tck-dynamic.war";
    private static final String TEST = "removeHero";
    private static final String HERO = "Starlord";
    private static final String RESTORE = "tck.restoreHero";

    @Override
    public void beforeInvocation(IInvokedMethod method, ITestResult result) {
        // Arquillian replaces the test data with its toString() once the test ran
        Object[] parameters = result.getParameters();
        if (method.isTestMethod() && parameters.length > 0 && parameters[0] != null
            && parameters[0].getClass().getName().equals(EXECUTION_DATA) && TEST.equals(name(parameters[0]))) {
            result.setAttribute(RESTORE, true);
        }
    }

    @Override
    public void afterInvocation(IInvokedMethod method, ITestResult result) {
        if (result.getAttribute(RESTORE) == null) {
            return;
        }
        ApplicationContext context = MicronautDeployableContainer.deployed(DEPLOYMENT)
            .orElseThrow(() -> new IllegalStateException(DEPLOYMENT + " is not deployed"));
        HeroDatabase database = context.getBean(HeroDatabase.class);
        if (find(database, HERO).isPresent()) {
            return;
        }
        // a new database, which loads the heroes of the application as the deployed one did
        HeroDatabase loaded = context.createBean(HeroDatabase.class);
        SuperHero hero = find(loaded, HERO)
            .orElseThrow(() -> new IllegalStateException("The application loads no " + HERO));
        try {
            // with the teams of the deployed database, which replace those of the new one
            database.addHero(hero);
        } catch (DuplicateSuperHeroException e) {
            throw new IllegalStateException("Unable to restore " + HERO, e);
        }
    }

    private static Optional<SuperHero> find(HeroDatabase database, String name) {
        return database.getAllHeroes().stream().filter(hero -> name.equals(hero.getName())).findFirst();
    }

    private static Object name(Object data) {
        try {
            return data.getClass().getMethod("getName").invoke(data);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Unable to read the name of " + data, e);
        }
    }
}
