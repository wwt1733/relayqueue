package io.github.wwt1733.relay;

import static io.github.wwt1733.relay.Task.*;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.*;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api")
public class JobsApi {

    private final JobService service;
    private final JobStore store;

    public JobsApi(JobService service, JobStore store) {
        this.service = service;
        this.store = store;
    }

    @GetMapping("/lanes")
    public List<Lane> lanes() {
        return store.lanes();
    }

    @GetMapping("/stats")
    public List<Stats> stats() {
        return store.stats();
    }

    @GetMapping("/lanes/{lane}/workers")
    public List<JobStore.Worker> workers(@PathVariable String lane) {
        return store.workers(lane);
    }

    @PutMapping("/lanes/{lane}")
    public Lane configure(
        @PathVariable @Pattern(regexp = NAME) String lane,
        @Valid @RequestBody Settings settings
    ) {
        return service.settings(lane, settings);
    }

    @PostMapping("/lanes/{lane}/jobs")
    public Job submit(@PathVariable @Pattern(regexp = NAME) String lane, @Valid @RequestBody Submit body) {
        return service.submit(lane, body);
    }

    @GetMapping("/lanes/{lane}/jobs")
    public List<Job> list(
        @PathVariable @Pattern(regexp = NAME) String lane,
        @RequestParam(required = false) State state,
        @RequestParam(defaultValue = "60") @Min(1) @Max(300) int limit
    ) {
        return store.recent(lane, state, limit);
    }

    @GetMapping("/jobs/{id}")
    public Job job(@PathVariable String id) {
        return store.job(id, false);
    }

    @GetMapping("/jobs/{id}/history")
    public List<History> audit(@PathVariable String id) {
        return store.log(id);
    }

    @PostMapping("/jobs/{id}/cancel")
    public Job cancel(@PathVariable String id, @Valid @RequestBody Revision rev) {
        return service.cancel(id, rev);
    }

    @PostMapping("/jobs/{id}/replay")
    public Job replay(@PathVariable String id) {
        return service.replay(id);
    }

    @PostMapping("/worker/{lane}/claim")
    public List<Dispatch> claim(
        @PathVariable @Pattern(regexp = NAME) String lane,
        @Valid @RequestBody Pull claim
    ) {
        return service.claim(lane, claim);
    }

    @PostMapping("/worker/jobs/{id}/heartbeat")
    public Map<String, Long> beat(@PathVariable String id, @Valid @RequestBody Proof proof) {
        return Map.of("deadlineMs", service.heartbeat(id, proof));
    }

    @PostMapping("/worker/jobs/{id}/settle")
    public Job settle(@PathVariable String id, @Valid @RequestBody Result result) {
        return service.settle(id, result);
    }
}

@RestControllerAdvice
class Problems {

    @ExceptionHandler(Conflict.class)
    @ResponseStatus(HttpStatus.CONFLICT)
    Map<String, String> conflict(Conflict e) {
        return Map.of("error", e.getMessage());
    }

    @ExceptionHandler(DuplicateKeyException.class)
    @ResponseStatus(HttpStatus.CONFLICT)
    Map<String, String> duplicate() {
        return Map.of("error", "already_exists");
    }

    @ExceptionHandler(Missing.class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    Map<String, String> missing() {
        return Map.of("error", "not_found");
    }

    @ExceptionHandler(IllegalArgumentException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    Map<String, String> invalid() {
        return Map.of("error", "invalid_arguments");
    }
}
