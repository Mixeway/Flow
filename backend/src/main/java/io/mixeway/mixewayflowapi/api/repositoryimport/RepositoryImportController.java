package io.mixeway.mixewayflowapi.api.repositoryimport;

import io.mixeway.mixewayflowapi.api.repositoryimport.RepositoryImportDtos.DiscoverRequest;
import io.mixeway.mixewayflowapi.api.repositoryimport.RepositoryImportDtos.DiscoverResponse;
import io.mixeway.mixewayflowapi.api.repositoryimport.RepositoryImportDtos.ImportRequest;
import io.mixeway.mixewayflowapi.api.repositoryimport.RepositoryImportDtos.ImportResult;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.security.Principal;
import java.util.List;

/** The add-repositories wizard: list what a provider holds, then add the chosen repositories to a team. */
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v2/repositories")
public class RepositoryImportController {

    private final RepositoryImportService repositoryImportService;

    @PreAuthorize("hasAuthority('TEAM_MANAGER')")
    @PostMapping("/discover")
    public DiscoverResponse discover(@RequestBody DiscoverRequest request, Principal principal) {
        return repositoryImportService.discover(request, principal);
    }

    @PreAuthorize("hasAuthority('TEAM_MANAGER')")
    @PostMapping("/import")
    public List<ImportResult> importRepositories(@RequestBody ImportRequest request, Principal principal) {
        return repositoryImportService.importRepositories(request, principal);
    }
}
