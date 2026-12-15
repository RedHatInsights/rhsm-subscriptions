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

import com.redhat.swatch.faulttolerance.api.RetryWithExponentialBackoff;
import io.quarkus.arc.AbstractAnnotationLiteral;
import io.quarkus.arc.runtime.InterceptorBindings;
import io.quarkus.runtime.configuration.DurationConverter;
import io.smallrye.faulttolerance.api.FaultTolerance;
import jakarta.annotation.Priority;
import jakarta.interceptor.AroundInvoke;
import jakarta.interceptor.Interceptor;
import jakarta.interceptor.InvocationContext;
import java.time.Duration;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.eclipse.microprofile.config.Config;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

@RetryWithExponentialBackoff
@Interceptor
@Priority(jakarta.interceptor.Interceptor.Priority.PLATFORM_BEFORE + 1)
public class RetryWithExponentialBackoffInterceptor {

  private static final Logger logger =
      LoggerFactory.getLogger(RetryWithExponentialBackoffInterceptor.class);
  private static final String PROPERTY_START = "${";
  private static final String PROPERTY_END = "}";
  private static final String PROPERTY_DEFAULT = ":";

  /**
   * SmallRye Fault Tolerance applies this default when the retry builder is not given a max retries
   * value; resolving it here keeps the failure logs in sync with the actual policy.
   */
  private static final int DEFAULT_MAX_RETRIES = 3;

  private final Config config;

  public RetryWithExponentialBackoffInterceptor(Config config) {
    this.config = config;
  }

  @AroundInvoke
  public Object intercept(InvocationContext context) throws Exception {
    Optional<RetryWithExponentialBackoff> interceptionContext =
        getArcCacheInterceptionContext(context);
    if (interceptionContext.isEmpty()) {
      return context.proceed();
    }

    var binding = interceptionContext.get();
    var retry = FaultTolerance.create().withRetry();
    // Resolve the effective retry count once so the policy and the failure logs agree.
    int effectiveMaxRetries =
        getOptionalValue(binding.maxRetries(), Integer.class).orElse(DEFAULT_MAX_RETRIES);
    retry.maxRetries(effectiveMaxRetries);
    var duration = getOptionalValue(binding.delay(), Duration.class);
    if (duration.isPresent()) {
      retry.delay(duration.get().toMillis(), ChronoUnit.MILLIS);
    }

    if (binding.retryOn() != null) {
      retry.retryOn(List.of(binding.retryOn()));
    }

    var exponentialBackoff = retry.withExponentialBackoff();
    getOptionalValue(binding.factor(), Integer.class).ifPresent(exponentialBackoff::factor);
    getOptionalValue(binding.maxDelay(), Duration.class)
        .ifPresent(maxDelay -> exponentialBackoff.maxDelay(maxDelay.toMillis(), ChronoUnit.MILLIS));
    retry = exponentialBackoff.done();

    String method = getMethod(context);
    AtomicInteger attempts = new AtomicInteger();
    return retry
        .done()
        .withDescription(method)
        .build()
        .call(() -> {
          try {
            return context.proceed();
          } catch (Exception e) {
            logFailedAttempt(method, attempts.incrementAndGet(), effectiveMaxRetries, binding, e);
            throw e;
          }
        });
  }

  /**
   * Records each failed invocation attempt so that retried failures (e.g. database deadlocks)
   * remain visible in the logs instead of being silently absorbed by the retry mechanism.
   *
   * @param maxRetries the effective retry limit for the invocation, already including the default
   *     of {@link #DEFAULT_MAX_RETRIES} when none is configured; a negative value means unlimited
   */
  void logFailedAttempt(
      String method,
      int attempt,
      int maxRetries,
      RetryWithExponentialBackoff binding,
      Exception e) {
    // Only the exception message is logged to keep the retry warnings concise; a null message
    // (e.g. from a bare NPE) falls back to the exception class name so the reason is never blank.
    String reason = e.getMessage() != null ? e.getMessage() : e.getClass().getName();
    if (!isRetryable(e, binding)) {
      logger.error(
          "Invocation of {} failed on attempt {}; the exception is not retryable and will not"
              + " be retried; failure: {}",
          method,
          attempt,
          reason);
      return;
    }
    if (maxRetries >= 0 && attempt > maxRetries) {
      logger.error(
          "Invocation of {} failed on attempt {}; all {} configured retries have been exhausted;"
              + " failure: {}",
          method,
          attempt,
          maxRetries,
          reason);
      return;
    }
    if (maxRetries < 0) {
      logger.warn(
          "Invocation of {} failed on attempt {}; the invocation is eligible for another retry"
              + " (retry count is not limited, but the retry duration limit still applies);"
              + " failure: {}",
          method,
          attempt,
          reason);
    } else {
      logger.warn(
          "Invocation of {} failed on attempt {}; the invocation is eligible for another retry"
              + " (up to {} retries); failure: {}",
          method,
          attempt,
          maxRetries,
          reason);
    }
  }

  private boolean isRetryable(Throwable t, RetryWithExponentialBackoff binding) {
    Class<? extends Throwable>[] retryOn = binding.retryOn();
    if (retryOn == null) {
      return true;
    }
    // Match SmallRye Fault Tolerance, which considers the exception and its entire cause chain
    // when deciding whether a failure is retryable (e.g. a PersistenceException wrapping a
    // deadlock exception). The seen-set guards against cycles in the cause chain, mirroring
    // SmallRye's identity-based protection.
    Set<Throwable> alreadySeen = Collections.newSetFromMap(new IdentityHashMap<>());
    for (Throwable current = t;
        current != null && alreadySeen.add(current);
        current = current.getCause()) {
      for (Class<? extends Throwable> retryOnType : retryOn) {
        if (retryOnType.isAssignableFrom(current.getClass())) {
          return true;
        }
      }
    }
    return false;
  }

  private String getMethod(InvocationContext context) {
    return String.format(
        "%s.%s", context.getMethod().getDeclaringClass().getName(), context.getMethod().getName());
  }

  @SuppressWarnings("unchecked")
  private <T> Optional<T> getOptionalValue(String property, Class<T> clazz) {
    if (!isNotEmpty(property)) {
      return Optional.empty();
    }

    if (!hasComputedProperties(property)) {
      // it's not a computed property, but directly the value, we need to only cast it.
      return Optional.of((T) parseValue(property, clazz));
    }

    List<String> computedProperties = getComputedProperties(property);
    for (String rawComputedProperty : computedProperties) {
      T value = null;
      String computedProperty = rawComputedProperty;
      if (rawComputedProperty.contains(PROPERTY_DEFAULT)) {
        int splitPosition = computedProperty.indexOf(PROPERTY_DEFAULT);
        String valueAsStr = computedProperty.substring(splitPosition + PROPERTY_DEFAULT.length());
        computedProperty = computedProperty.substring(0, splitPosition);

        if (hasComputedProperties(valueAsStr)) {
          value = getOptionalValue(valueAsStr, clazz).orElse(null);
        } else {
          value = (T) parseValue(valueAsStr, clazz);
        }
      }

      Optional<T> optionalValue = config.getOptionalValue(computedProperty, clazz);
      if (optionalValue.isPresent()) {
        // found the value in the configuration:
        return optionalValue;
      } else if (value != null) {
        // otherwise take the default value:
        return Optional.of(value);
      }
    }

    return Optional.empty();
  }

  private Optional<RetryWithExponentialBackoff> getArcCacheInterceptionContext(
      InvocationContext invocationContext) {
    Set<AbstractAnnotationLiteral> bindings =
        InterceptorBindings.getInterceptorBindingLiterals(invocationContext);
    if (bindings == null) {
      logger.trace("Interceptor bindings not found in ArC");
      // This should only happen when the interception is not managed by Arc.
      return Optional.empty();
    }

    for (AbstractAnnotationLiteral binding : bindings) {
      if (binding.annotationType().isAssignableFrom((RetryWithExponentialBackoff.class))) {
        return Optional.of((RetryWithExponentialBackoff) binding);
      }
    }

    return Optional.empty();
  }

  private static Object parseValue(String value, Class<?> clazz) {
    if (String.class == clazz) {
      return value;
    }
    if (Duration.class == clazz) {
      return DurationConverter.parseDuration(value);
    }
    if (Boolean.class == clazz) {
      return Boolean.parseBoolean(value);
    }
    if (Integer.class == clazz) {
      return Integer.parseInt(value);
    }
    if (Long.class == clazz) {
      return Long.parseLong(value);
    }
    if (Float.class == clazz) {
      return Float.parseFloat(value);
    }
    if (Double.class == clazz) {
      return Double.parseDouble(value);
    }
    throw new UnsupportedOperationException(
        "Unsupported type '" + clazz + "' in @RetryWithExponentialBackoff");
  }

  private static boolean hasComputedProperties(String rawValue) {
    return isNotEmpty(rawValue) && rawValue.contains(PROPERTY_START);
  }

  private static List<String> getComputedProperties(String str) {
    if (!isNotEmpty(str)) {
      return List.of();
    }

    int closeLen = PROPERTY_END.length();
    int openLen = PROPERTY_START.length();
    List<String> list = new ArrayList<>();
    int end;
    for (int pos = 0; pos < str.length() - closeLen; pos = end + closeLen) {
      int start = str.indexOf(PROPERTY_START, pos);
      end = str.indexOf(PROPERTY_END, start);
      if (start < 0 || end < 0) {
        break;
      }

      start += openLen;

      String currentStr = str.substring(start);
      String tentative = currentStr.substring(0, end - start);
      while (countMatches(tentative, PROPERTY_START) != countMatches(tentative, PROPERTY_END)) {
        end++;
        if (end >= str.length()) {
          break;
        }

        tentative = currentStr.substring(0, end - start);
      }

      list.add(tentative);
    }

    return list;
  }

  private static boolean isNotEmpty(String str) {
    return str != null && !str.isEmpty();
  }

  private static int countMatches(String str, String sub) {
    if (isNotEmpty(str) && isNotEmpty(sub)) {
      int count = 0;

      for (int idx = 0; (idx = str.indexOf(sub, idx)) != -1; idx += sub.length()) {
        ++count;
      }

      return count;
    } else {
      return 0;
    }
  }
}
