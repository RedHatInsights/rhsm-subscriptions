/*
 * Copyright Red Hat, Inc.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 *
 * Red Hat trademarks are not licensed under GPLv3. No permission is
 * granted to use or replicate Red Hat trademarks that are incorporated
 * in this software or its documentation.
 */
package com.redhat.swatch.faulttolerance.interceptors;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.redhat.swatch.faulttolerance.api.RetryWithExponentialBackoff;
import java.lang.annotation.Annotation;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import org.jboss.logmanager.Level;
import org.jboss.logmanager.LogContext;
import org.jboss.logmanager.Logger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Focused tests for the log messages emitted by {@link
 * RetryWithExponentialBackoffInterceptor#logFailedAttempt(String, int, Integer,
 * RetryWithExponentialBackoff, Exception)}.
 *
 * <p>The messages must distinguish three outcomes: a non-retryable failure (logged as an error), a
 * retryable failure with retries remaining (logged as a warning), and a retryable failure where all
 * configured retries have been exhausted (logged as an error).
 */
class RetryWithExponentialBackoffInterceptorLogFailedAttemptTest {

  private static final String METHOD = "com.example.MyService.process";

  /**
   * SLF4J binds to slf4j-jboss-logmanager, which resolves loggers from the default log context.
   * Capturing must therefore attach the handler to the logger from that same context.
   */
  private static final Logger LOGGER =
      LogContext.getLogContext().getLogger(RetryWithExponentialBackoffInterceptor.class.getName());

  private final RecordingHandler handler = new RecordingHandler();
  private final RetryWithExponentialBackoffInterceptor interceptor =
      new RetryWithExponentialBackoffInterceptor(null);

  @BeforeEach
  void setUp() {
    handler.records.clear();
    LOGGER.setUseParentHandlers(false);
    LOGGER.setLevel(Level.ALL);
    LOGGER.addHandler(handler);
  }

  @AfterEach
  void tearDown() {
    LOGGER.removeHandler(handler);
    LOGGER.setUseParentHandlers(true);
  }

  @Test
  void testNonRetryableFailureIsLoggedAsErrorWithoutRetryHint() {
    var failure = new RuntimeException("boom");

    interceptor.logFailedAttempt(METHOD, 1, 3, binding(NullPointerException.class), failure);

    assertLogged(
        Level.ERROR,
        "Invocation of com.example.MyService.process failed on attempt 1; the exception is not"
            + " retryable and will not be retried; failure: boom");
  }

  @Test
  void testRetryableFailureWithRetriesRemainingIsLoggedAsWarn() {
    var failure = new RuntimeException("deadlock detected");

    interceptor.logFailedAttempt(METHOD, 2, 3, binding(RuntimeException.class), failure);

    assertLogged(
        Level.WARN,
        "Invocation of com.example.MyService.process failed on attempt 2; the invocation is"
            + " eligible for another retry (up to 3 retries); failure: deadlock detected");
  }

  @Test
  void testExhaustedRetriesAreLoggedAsError() {
    var failure = new RuntimeException("deadlock detected");

    // maxRetries = 3 means the 4th attempt is beyond the last configured retry.
    interceptor.logFailedAttempt(METHOD, 4, 3, binding(RuntimeException.class), failure);

    assertLogged(
        Level.ERROR,
        "Invocation of com.example.MyService.process failed on attempt 4; all 3 configured"
            + " retries have been exhausted; failure: deadlock detected");
  }

  @Test
  void testRetryableFailureWithUnlimitedRetriesIsLoggedAsWarn() {
    var failure = new RuntimeException("boom");

    interceptor.logFailedAttempt(METHOD, 1, -1, binding(RuntimeException.class), failure);

    assertLogged(
        Level.WARN,
        "Invocation of com.example.MyService.process failed on attempt 1; the invocation is"
            + " eligible for another retry (retry count is not limited, but the retry duration"
            + " limit still applies); failure: boom");
  }

  @Test
  void testNullRetryOnRetriesEverything() {
    var failure = new RuntimeException("boom");

    // A null retryOn means every exception is retryable, even one that doesn't match a type.
    interceptor.logFailedAttempt(
        METHOD, 1, 3, binding((Class<? extends Throwable>[]) null), failure);

    assertLogged(
        Level.WARN,
        "Invocation of com.example.MyService.process failed on attempt 1; the invocation is"
            + " eligible for another retry (up to 3 retries); failure: boom");
  }

  @Test
  void testFailureWithoutMessageFallsBackToExceptionClassName() {
    var failure = new RuntimeException();

    interceptor.logFailedAttempt(METHOD, 1, 3, binding(RuntimeException.class), failure);

    assertLogged(
        Level.WARN,
        "Invocation of com.example.MyService.process failed on attempt 1; the invocation is"
            + " eligible for another retry (up to 3 retries); failure:"
            + " java.lang.RuntimeException");
  }

  @Test
  void testCauseChainMatchIsRetryable() {
    var failure =
        new RuntimeException("wrapper", new IllegalArgumentException("deadlock detected"));

    // The top-level exception does not match retryOn, but its cause does; SmallRye retries such
    // failures, so the log must not claim the invocation will not be retried.
    interceptor.logFailedAttempt(METHOD, 1, 3, binding(IllegalArgumentException.class), failure);

    assertLogged(
        Level.WARN,
        "Invocation of com.example.MyService.process failed on attempt 1; the invocation is"
            + " eligible for another retry (up to 3 retries); failure: wrapper");
  }

  @Test
  void testNoMatchInCauseChainIsNotRetryable() {
    var failure = new RuntimeException("wrapper", new IllegalArgumentException("boom"));

    interceptor.logFailedAttempt(METHOD, 1, 3, binding(NullPointerException.class), failure);

    assertLogged(
        Level.ERROR,
        "Invocation of com.example.MyService.process failed on attempt 1; the exception is not"
            + " retryable and will not be retried; failure: wrapper");
  }

  @Test
  void testCauseChainCycleDoesNotLoopForever() {
    var first = new RuntimeException("first");
    var second = new RuntimeException("second", first);
    first.initCause(second); // first -> second -> first: a cycle

    interceptor.logFailedAttempt(METHOD, 1, 3, binding(IllegalStateException.class), first);

    // Completing this assertion at all proves the cycle guard works.
    assertLogged(
        Level.ERROR,
        "Invocation of com.example.MyService.process failed on attempt 1; the exception is not"
            + " retryable and will not be retried; failure: first");
  }

  private void assertLogged(Level expectedLevel, String expectedMessage) {
    assertEquals(1, handler.records.size(), "expected exactly one log record");
    LogRecord record = handler.records.get(0);
    assertEquals(expectedLevel, record.getLevel());
    assertEquals(expectedMessage, record.getMessage());
  }

  /**
   * The SLF4J binding pre-formats parameterized messages before publishing the record, so the raw
   * message of the captured record already contains the substituted arguments.
   */
  private static final class RecordingHandler extends Handler {

    private final List<LogRecord> records = new ArrayList<>();

    @Override
    public void publish(LogRecord record) {
      if (record != null) {
        records.add(record);
      }
    }

    @Override
    public void flush() {}

    @Override
    public void close() {}
  }

  @SafeVarargs
  private static RetryWithExponentialBackoff binding(Class<? extends Throwable>... retryOn) {
    return new RetryWithExponentialBackoff() {

      @Override
      public String maxRetries() {
        return "";
      }

      @Override
      public String delay() {
        return "";
      }

      @Override
      public String factor() {
        return "";
      }

      @Override
      public String maxDelay() {
        return "";
      }

      @Override
      public Class<? extends Throwable>[] retryOn() {
        return retryOn;
      }

      @Override
      public Class<? extends Annotation> annotationType() {
        return RetryWithExponentialBackoff.class;
      }
    };
  }
}
