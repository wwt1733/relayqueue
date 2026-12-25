package io.github.wwt1733.relay;

import static io.github.wwt1733.relay.Task.*;

import java.util.*;
import org.springframework.aop.support.AopUtils;
import org.springframework.stereotype.Service;

/** Jobs select an allowlisted handler. Task data is never interpreted as a class name or shell command. */
@Service
public class Execution {

    public interface Handler {
        String run(Job job) throws Exception;
    }

    public static class InvalidWork extends RuntimeException {

        public InvalidWork(String reason) {
            super(reason);
        }
    }

    private final Map<String, Handler> registry = new HashMap<>();

    public Execution(List<Handler> handlers) {
        for (var handler : handlers) {
            var spec = AopUtils.getTargetClass(handler).getAnnotation(RelayHandler.class);
            if (
                spec == null || registry.putIfAbsent(spec.name(), handler) != null
            ) throw new IllegalStateException("Missing or duplicate handler registration");
        }
    }

    public Result run(Dispatch d) {
        var job = d.job();
        var proof = new Proof(job.owner(), d.leaseId());
        var handler = registry.get(job.work().handler());
        if (handler == null) return new Result(proof, false, true, "unknown handler");
        try {
            String detail = handler.run(job);
            return new Result(proof, true, false, detail.substring(0, Math.min(512, detail.length())));
        } catch (InvalidWork invalid) {
            return new Result(proof, false, true, "invalid business input");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return new Result(proof, false, false, "worker interrupted");
        } catch (Exception failure) {
            return new Result(proof, false, false, "handler failed: " + failure.getClass().getSimpleName());
        }
    }
}
