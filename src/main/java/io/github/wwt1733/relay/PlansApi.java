package io.github.wwt1733.relay;

import java.util.List;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Pattern;
import org.springframework.web.bind.annotation.*;
import static io.github.wwt1733.relay.PlanService.*;

@RestController
@RequestMapping("/api/lanes/{lane}/plans")
public class PlansApi {
    private final PlanService plans;
    public PlansApi(PlanService plans) { this.plans=plans; }

    @GetMapping public List<Plan> all(@PathVariable @Pattern(regexp=Task.NAME) String lane) {
        return plans.list(lane);
    }

    @PutMapping("/{id}") public Plan save(@PathVariable @Pattern(regexp=Task.NAME) String lane,
                                          @PathVariable @Pattern(regexp=Task.NAME) String id,
                                          @Valid @RequestBody Definition plan) {
        return plans.save(lane,id,plan);
    }
}
