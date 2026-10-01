package gov.nist.eee.validation;

import com.fasterxml.jackson.annotation.JsonAutoDetect;
import com.fasterxml.jackson.annotation.PropertyAccessor;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.MapperFeature;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;
import gov.nist.eee.config.E3Settings;
import gov.nist.eee.object.input.Input;
import gov.nist.eee.util.Result;
import gov.nist.eee.validation.error.InvalidRequestException;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Proves that one {@link InputParser} can serve concurrent requests, which is what lets the web API build it once at
 * startup instead of once per request.
 *
 * <p>The assertions compare against the parser's own single-threaded result rather than against hard-coded values, so this
 * test cannot fail for a reason that belongs to {@link InputParserTest}.
 */
class InputParserConcurrencyTest {
    private static final int THREADS = 8;
    private static final int PARSES_PER_THREAD = 25;

    private final ObjectMapper mapper = JsonMapper.builder()
            .configure(MapperFeature.ACCEPT_CASE_INSENSITIVE_ENUMS, true)
            .configure(DeserializationFeature.ACCEPT_SINGLE_VALUE_AS_ARRAY, true)
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
            .configure(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES, false)
            .configure(SerializationFeature.FAIL_ON_EMPTY_BEANS, false)
            .changeDefaultVisibility(visibility -> visibility.withVisibility(PropertyAccessor.ALL, JsonAutoDetect.Visibility.ANY))
            .build();

    private static String sampleRequest() throws IOException {
        try (InputStream stream = InputParserConcurrencyTest.class.getResourceAsStream("/sample-request.json")) {
            assertNotNull(stream, "the sample request fixture is missing");
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static Input valueOf(Result<Input, ?> result) {
        assertInstanceOf(Result.Success.class, result, "expected a successful parse");
        return ((Result.Success<Input, ?>) result).value();
    }

    /**
     * The same request, parsed by many threads at once through one shared parser, must bind identically every time.
     */
    @Test
    void oneParserBindsIdenticallyOnEveryThread() throws Exception {
        var payload = sampleRequest();
        var parser = new InputParser(mapper, E3Settings.from(Map.of()));

        ExecutorService executor = Executors.newFixedThreadPool(THREADS);

        try {
            var futures = new ArrayList<Future<Input>>();

            // Every thread starts on the same latch, so they collide inside the schema rather than trickling through it.
            var startTogether = new CyclicBarrier(THREADS);

            for (int thread = 0; thread < THREADS; thread++) {
                futures.add(executor.submit(parsing(parser, payload, startTogether)));
            }

            List<Input> results = new ArrayList<>();
            for (var future : futures) results.add(future.get(60, TimeUnit.SECONDS));

            var expected = results.get(0);
            assertNotNull(expected.analysis(), "the fixture should bind an analysis");
            assertEquals(9, expected.bcnObjects().size(), "the fixture should bind nine BCNs");

            for (int i = 1; i < results.size(); i++)
                assertEquals(expected, results.get(i),
                        "thread " + i + " bound a different input from thread 0 under a shared parser");
        } finally {
            executor.shutdownNow();
        }
    }

    /**
     * A failed parse is a value rather than an exception, so a shared parser must report failures per call and never leak
     * one call's violations into another's result.
     */
    @Test
    void aSharedParserKeepsFailuresLocalToTheirOwnCall() throws Exception {
        var invalid = sampleRequest().replace("\"studyPeriod\": 2", "\"studyPeriod\": \"not a number\"");

        // Guard the premise: if this replacement stopped breaking the schema the test would be asserting nothing.
        assertTrue(invalid.contains("not a number"), "the fixture should contain the studyPeriod being replaced");

        var parser = new InputParser(mapper, E3Settings.from(Map.of()));
        assertInstanceOf(Result.Failure.class, parser.parse(invalid), "the premise is that this request is rejected");

        var executor = Executors.newFixedThreadPool(THREADS);
        try {
            var startTogether = new CyclicBarrier(THREADS);
            var futures = new ArrayList<Future<Result<Input, ?>>>();

            for (int thread = 0; thread < THREADS; thread++) {
                var payload = thread % 2 == 0 ? invalid : sampleRequest();
                futures.add(executor.submit(() -> {
                    startTogether.await(30, TimeUnit.SECONDS);
                    return parser.parse(payload);
                }));
            }

            int failures = 0;
            for (var future : futures) {
                if (future.get(60, TimeUnit.SECONDS) instanceof Result.Failure<?, ?> failure) {
                    assertEquals("[$.analysisObject.studyPeriod: string found, integer expected]",
                            failure.error().toString());
                    failures++;
                }
            }

            assertEquals(THREADS / 2, failures,
                    "each thread's outcome should depend only on its own request, so exactly half should fail");
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void concurrentMalformedBodiesDoNotPoisonAColdParser() throws Exception {
        var payload = sampleRequest();
        var parser = new InputParser(mapper, E3Settings.from(Map.of("E3_ENABLE_UNCERTAINTY", "true")));
        var executor = Executors.newFixedThreadPool(THREADS);
        try {
            var startTogether = new CyclicBarrier(THREADS);
            var futures = new ArrayList<Future<Boolean>>();
            for (int thread = 0; thread < THREADS; thread++) {
                var malformed = thread % 2 == 0;
                futures.add(executor.submit(() -> {
                    startTogether.await(30, TimeUnit.SECONDS);
                    for (int i = 0; i < PARSES_PER_THREAD; i++) {
                        if (malformed) {
                            assertThrows(InvalidRequestException.class, () -> parser.parse("{"));
                        } else {
                            assertEquals(9, valueOf(parser.parse(payload)).bcnObjects().size());
                        }
                    }
                    return true;
                }));
            }
            for (var future : futures) assertTrue(future.get(60, TimeUnit.SECONDS));
        } finally {
            executor.shutdownNow();
        }
    }

    /**
     * A task parsing the same payload repeatedly, released together with the other threads.
     */
    private static Callable<Input> parsing(final InputParser parser, final String payload,
                                          final CyclicBarrier startTogether) {
        return () -> {
            startTogether.await(30, TimeUnit.SECONDS);

            Input last = null;
            for (int i = 0; i < PARSES_PER_THREAD; i++) last = valueOf(parser.parse(payload));
            return last;
        };
    }
}