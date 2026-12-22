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

import org.testng.IInvokedMethod;
import org.testng.IInvokedMethodListener;
import org.testng.ITestResult;
import org.testng.SkipException;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeMap;
import java.util.logging.Logger;
import java.util.stream.Collectors;

/**
 * Reports the TCK tests that are known to fail as skipped, with the reason, and fails a test that
 * is listed as a known failure but passes, so that the list stays current.
 *
 * <p>The list is the properties file named by the {@code tck.knownFailures} system property. Each
 * key is a test: {@code schema/<csv file>/<row>} for a row of the schema tests,
 * {@code execution/<test name>} for an execution test, and {@code schema/response} for the
 * download of the schema. Its value is its causes, separated by commas, each of which a
 * {@code cause.<name>} key must describe; a cause that no test has is an error too. Its
 * {@code failure.<test>} key is a part of the message it fails with: a listed test that fails for
 * another reason, such as a connection that is refused, is still a failure.</p>
 *
 * <p>The outcome of each test, and each known failure that did not run, is written to the file
 * named by the {@code tck.report} system property, one line for each test.</p>
 */
public class KnownFailuresListener implements IInvokedMethodListener {

    private static final Logger LOG = Logger.getLogger(KnownFailuresListener.class.getName());
    private static final String CAUSE = "cause.";
    private static final String FAILURE = "failure.";
    private static final String ID = "tck.id";
    private static final String SCHEMA_DATA = "org.eclipse.microprofile.graphql.tck.dynamic.schema.TestData";
    private static final String EXECUTION_DATA = "org.eclipse.microprofile.graphql.tck.dynamic.execution.TestData";

    private final Properties knownFailures = load();
    private final Set<String> seen = new HashSet<>();
    private final Map<String, String> outcomes = new TreeMap<>();

    @Override
    public void beforeInvocation(IInvokedMethod method, ITestResult result) {
        String id = method.isTestMethod() ? id(result) : null;
        if (id != null) {
            // Arquillian replaces the test data with its toString() once the test ran
            result.setAttribute(ID, id);
        }
    }

    @Override
    public void afterInvocation(IInvokedMethod method, ITestResult result) {
        if (!method.isTestMethod() || !(result.getAttribute(ID) instanceof String id)) {
            return;
        }
        seen.add(id);
        String cause = knownFailures.getProperty(id);
        if (cause == null) {
            if (result.getStatus() == ITestResult.FAILURE) {
                // the name of a test of the TCK does not tell which data it ran with
                Throwable failure = result.getThrowable();
                result.setThrowable(new AssertionError(id + ": " + (failure == null ? "failed" : failure.getMessage()), failure));
            }
            record(id, result);
            return;
        }
        String reason = causes(cause).stream()
            .map(name -> knownFailures.getProperty(CAUSE + name))
            .collect(Collectors.joining("; "));
        if (result.getStatus() == ITestResult.FAILURE) {
            Throwable failure = result.getThrowable();
            String message = failure == null ? "" : String.valueOf(failure.getMessage());
            String expected = knownFailures.getProperty(FAILURE + id);
            if (normalize(message).contains(normalize(expected))) {
                result.setStatus(ITestResult.SKIP);
                result.setThrowable(new SkipException("Known failure of " + id + " (" + reason + "): " + message));
            } else {
                result.setThrowable(new AssertionError(id + " is listed as a known failure (" + reason + ") that fails with \""
                    + expected + "\", but it failed with: " + (failure == null ? "no exception" : failure), failure));
            }
        } else if (result.getStatus() == ITestResult.SUCCESS) {
            result.setStatus(ITestResult.FAILURE);
            result.setThrowable(new AssertionError(id + " is listed as a known failure (" + reason
                + ") but passes: remove it from the known failures"));
        }
        record(id, result);
    }

    private void record(String id, ITestResult result) {
        String status = switch (result.getStatus()) {
            case ITestResult.SUCCESS -> "passed";
            case ITestResult.SKIP -> "skipped";
            default -> "failed";
        };
        Throwable throwable = result.getThrowable();
        String message = throwable == null || throwable.getMessage() == null ? ""
            : " " + normalize(throwable.getMessage());
        outcomes.put(id, status + message);
        writeReport();
    }

    /**
     * Writes the outcome of each test that ran so far, and the known failures that did not run,
     * to the report, after each test: TestNG gives a listener no event after the last of them.
     */
    private void writeReport() {
        String report = System.getProperty("tck.report");
        if (report == null) {
            return;
        }
        Map<String, String> lines = new TreeMap<>(outcomes);
        for (String key : knownFailures.stringPropertyNames()) {
            if (isTest(key) && !seen.contains(key)) {
                lines.put(key, "not-run, but listed as a known failure");
            }
        }
        StringBuilder text = new StringBuilder();
        lines.forEach((id, outcome) -> text.append(id).append(' ').append(outcome).append('\n'));
        try {
            Path path = Path.of(report);
            if (path.getParent() != null) {
                Files.createDirectories(path.getParent());
            }
            Files.writeString(path, text);
        } catch (IOException e) {
            LOG.warning("Unable to write the outcomes of the TCK to " + report + ": " + e.getMessage());
        }
    }

    private static String id(ITestResult result) {
        Object[] parameters = result.getParameters();
        Object data = parameters.length > 0 ? parameters[0] : null;
        String type = data == null ? "" : data.getClass().getName();
        if (type.equals(SCHEMA_DATA)) {
            return "schema/" + property(data, "getName") + "/" + property(data, "getCount");
        }
        if (type.equals(EXECUTION_DATA)) {
            return "execution/" + property(data, "getName");
        }
        if ("testResponse".equals(result.getMethod().getMethodName())) {
            return "schema/response";
        }
        return null;
    }

    private static Object property(Object data, String getter) {
        try {
            return data.getClass().getMethod(getter).invoke(data);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Unable to read " + getter + " of " + data, e);
        }
    }

    private static String normalize(String message) {
        return message.replaceAll("\\s+", " ");
    }

    /**
     * @return whether a key of the known failures is a test, rather than the description of a
     * cause or the message of a failure
     */
    private static boolean isTest(String key) {
        return !key.startsWith(CAUSE) && !key.startsWith(FAILURE);
    }

    private static List<String> causes(String value) {
        return Arrays.stream(value.split(",")).map(String::strip).filter(name -> !name.isEmpty()).toList();
    }

    private static Properties load() {
        Properties properties = new Properties();
        String file = System.getProperty("tck.knownFailures");
        if (file == null) {
            return properties;
        }
        try (InputStream in = Files.newInputStream(Path.of(file))) {
            properties.load(in);
        } catch (IOException e) {
            throw new IllegalStateException("Unable to read the known failures " + file, e);
        }
        Set<String> described = new HashSet<>();
        Set<String> used = new HashSet<>();
        Set<String> tests = new HashSet<>();
        Set<String> failures = new HashSet<>();
        for (String key : properties.stringPropertyNames()) {
            if (key.startsWith(CAUSE)) {
                described.add(key.substring(CAUSE.length()));
            } else if (key.startsWith(FAILURE)) {
                if (properties.getProperty(key).isBlank()) {
                    throw new IllegalStateException("The known failures " + file + " have no message for " + key);
                }
                failures.add(key.substring(FAILURE.length()));
            } else {
                tests.add(key);
                used.addAll(causes(properties.getProperty(key)));
            }
        }
        if (!described.equals(used)) {
            Set<String> undescribed = new HashSet<>(used);
            undescribed.removeAll(described);
            Set<String> unused = new HashSet<>(described);
            unused.removeAll(used);
            throw new IllegalStateException("The known failures " + file + " have causes without a description "
                + undescribed + ", and descriptions of causes that no test has " + unused);
        }
        if (!tests.equals(failures)) {
            Set<String> withoutMessage = new HashSet<>(tests);
            withoutMessage.removeAll(failures);
            Set<String> withoutTest = new HashSet<>(failures);
            withoutTest.removeAll(tests);
            throw new IllegalStateException("The known failures " + file + " have tests without the message they fail with "
                + withoutMessage + ", and messages of tests that are not listed " + withoutTest);
        }
        return properties;
    }
}
