package io.github.wwt1733.relay;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.Map;

public final class Task {

    private Task() {}

    public static final String NAME = "[a-zA-Z0-9_-][a-zA-Z0-9_.-]{0,63}";
    public static final String REQUEST = "[A-Za-z0-9][A-Za-z0-9/_.:-]{0,119}";

    public enum State {
        QUEUED,
        RUNNING,
        RETRY,
        DONE,
        DEAD,
        CANCELLED,
    }

    public record Lane(String id, int capacity, boolean paused, int leaseMs, long revision) {}

    public record Settings(
        @Min(1) @Max(256) int capacity,
        boolean paused,
        @Min(2000) @Max(3600000) int leaseMs,
        @Min(0) long expectedRevision
    ) {}

    public record Work(
        @NotBlank @Pattern(regexp = NAME) String handler,
        @NotNull
        @Size(max = 32)
        Map<@NotBlank @Size(max = 64) String, @NotNull @Size(max = 1024) String> payload,
        @Min(0) @Max(9) int priority,
        @Min(1) @Max(30) int maxAttempts,
        @Min(100) @Max(3600000) int backoffMs
    ) {}

    public record Submit(
        @NotBlank @Pattern(regexp = REQUEST) String key,
        @NotNull @Valid Work work,
        @Min(0) @Max(31536000000L) long delayMs
    ) {}

    public record Job(
        String id,
        String lane,
        String key,
        Work work,
        long delayMs,
        State state,
        int attempts,
        long createdMs,
        long dueMs,
        Long deadlineMs,
        String owner,
        String outcome,
        long updatedMs,
        String replayOf,
        long revision
    ) {}

    public record Dispatch(Job job, String leaseId) {}

    public record Pull(@NotBlank @Pattern(regexp = NAME) String worker, @Min(1) @Max(64) int count) {}

    public record Proof(
        @NotBlank @Pattern(regexp = NAME) String worker,
        @NotBlank @Pattern(regexp = "[a-f0-9-]{36}") String leaseId
    ) {}

    public record Result(
        @NotNull @Valid Proof proof,
        @NotNull Boolean success,
        boolean permanent,
        @NotNull @Size(max = 512) String detail
    ) {}

    public record History(long id, long atMs, String action, int attempt, String actor, String detail) {}

    public record Revision(@Min(1) long expectedRevision) {}

    public record Stats(String lane, State state, long total) {}

    public static class Conflict extends RuntimeException {

        public Conflict(String why) {
            super(why);
        }
    }

    public static class Missing extends RuntimeException {}
}
