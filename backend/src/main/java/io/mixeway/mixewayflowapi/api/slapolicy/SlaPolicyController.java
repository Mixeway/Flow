package io.mixeway.mixewayflowapi.api.slapolicy;

import io.mixeway.mixewayflowapi.db.entity.Criticality;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;
import java.util.List;

@RestController
@RequestMapping("/api/v2/sla-policy")
@RequiredArgsConstructor
public class SlaPolicyController {

    private final SlaPolicyService slaPolicyService;

    @GetMapping
    public SlaPolicyService.Policies policies(Principal principal) {
        return slaPolicyService.policies(principal);
    }

    @PreAuthorize("hasAuthority('ADMIN')")
    @PutMapping("/global")
    public ResponseEntity<Void> replaceGlobal(@RequestBody List<SlaPolicyService.Rule> rules, Principal principal) {
        slaPolicyService.replaceGlobal(rules, principal);
        return ResponseEntity.noContent().build();
    }

    @PreAuthorize("hasAuthority('ADMIN')")
    @PutMapping("/criticality/{criticality}")
    public ResponseEntity<Void> replaceForCriticality(@PathVariable Criticality criticality,
                                                      @RequestBody List<SlaPolicyService.Rule> rules, Principal principal) {
        slaPolicyService.replaceForCriticality(criticality, rules, principal);
        return ResponseEntity.noContent().build();
    }

    @PreAuthorize("hasAuthority('TEAM_MANAGER')")
    @PutMapping("/teams/{teamId}")
    public ResponseEntity<Void> replaceForTeam(@PathVariable long teamId, @RequestBody List<SlaPolicyService.Rule> rules,
                                               Principal principal) {
        slaPolicyService.replaceForTeam(teamId, rules, principal);
        return ResponseEntity.noContent().build();
    }
}
