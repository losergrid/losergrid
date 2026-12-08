package org.losergrid.api.config;

import com.datastax.oss.driver.api.core.CqlSession;
import io.opentelemetry.api.trace.SpanKind;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.util.concurrent.CompletionStage;
import org.losergrid.indexer.Telemetry;

/**
 * Wraps a {@link CqlSession} so every {@code execute*} and {@code prepare*} call is a child span of
 * the calling request.
 *
 * <p>The driver's own {@code RequestTracker} runs on I/O threads and cannot see the caller's trace
 * context, so the spans are created here, on the calling thread, instead. Latency metrics come from
 * the driver's Micrometer integration, not from this wrapper.
 */
final class TracedCqlSession {

    private TracedCqlSession() {
    }

    static CqlSession wrap(CqlSession delegate, Telemetry telemetry) {
        InvocationHandler handler = (proxy, method, args) -> {
            String name = method.getName();
            boolean execute = name.equals("execute") || name.equals("executeAsync");
            boolean prepare = name.equals("prepare") || name.equals("prepareAsync");
            if (!execute && !prepare) {
                return invoke(delegate, method, args);
            }
            String spanName = execute ? "cassandra.execute" : "cassandra.prepare";
            boolean async = name.endsWith("Async");
            Telemetry.Op op = async
                    ? telemetry.detachedOp(spanName, null, SpanKind.CLIENT)
                    : telemetry.timedOp(spanName, null, SpanKind.CLIENT);
            op.span().setAttribute("db.system", "cassandra");
            try {
                Object result = invoke(delegate, method, args);
                if (async && result instanceof CompletionStage<?> stage) {
                    stage.whenComplete((r, t) -> {
                        if (t != null) {
                            op.fail(t);
                        }
                        op.close();
                    });
                    return result;
                }
                op.close();
                return result;
            } catch (Throwable t) {
                op.fail(t);
                op.close();
                throw t;
            }
        };
        return (CqlSession) Proxy.newProxyInstance(
                CqlSession.class.getClassLoader(), new Class<?>[] {CqlSession.class}, handler);
    }

    private static Object invoke(CqlSession delegate, java.lang.reflect.Method method, Object[] args)
            throws Throwable {
        try {
            return method.invoke(delegate, args);
        } catch (InvocationTargetException e) {
            throw e.getCause();
        }
    }
}
