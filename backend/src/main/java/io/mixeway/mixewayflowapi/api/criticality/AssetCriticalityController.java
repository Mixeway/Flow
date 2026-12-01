package io.mixeway.mixewayflowapi.api.criticality;

import io.mixeway.mixewayflowapi.db.entity.Criticality;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;

@RestController
@RequestMapping("/api/v2/criticality")
@RequiredArgsConstructor
public class AssetCriticalityController {

    private final AssetCriticalityService assetCriticalityService;

    public record CriticalityRequest(Criticality criticality) {
    }

    @PreAuthorize("hasAuthority('TEAM_MANAGER')")
    @PutMapping("/repositories/{id}")
    public ResponseEntity<Void> changeRepository(@PathVariable long id, @RequestBody CriticalityRequest request, Principal principal) {
        assetCriticalityService.changeRepository(id, request.criticality(), principal);
        return ResponseEntity.noContent().build();
    }

    @PreAuthorize("hasAuthority('TEAM_MANAGER')")
    @PutMapping("/cloud-subscriptions/{id}")
    public ResponseEntity<Void> changeCloudSubscription(@PathVariable long id, @RequestBody CriticalityRequest request, Principal principal) {
        assetCriticalityService.changeCloudSubscription(id, request.criticality(), principal);
        return ResponseEntity.noContent().build();
    }
}
