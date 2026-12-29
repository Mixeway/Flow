package io.mixeway.mixewayflowapi.api.coderepo.controller;

import io.mixeway.mixewayflowapi.api.coderepo.dto.*;
import io.mixeway.mixewayflowapi.api.coderepo.service.CodeRepoApiService;
import io.mixeway.mixewayflowapi.api.coderepo.service.InactiveTokenService;
import io.mixeway.mixewayflowapi.api.gitlabcicd.dto.GitLabCICDRequestDto;
import io.mixeway.mixewayflowapi.db.entity.CodeRepo;
import io.mixeway.mixewayflowapi.domain.coderepo.CreateCodeRepoService;
import io.mixeway.mixewayflowapi.domain.coderepo.DeleteCodeRepoService;
import io.mixeway.mixewayflowapi.exceptions.AccessTokenVerificationException;
import io.mixeway.mixewayflowapi.exceptions.CodeRepoNotFoundException;
import io.mixeway.mixewayflowapi.exceptions.ScanThrottledException;
import io.mixeway.mixewayflowapi.exceptions.TeamNotFoundException;
import io.mixeway.mixewayflowapi.exceptions.UnauthorizedException;
import io.mixeway.mixewayflowapi.utils.StatusDTO;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.security.Principal;
import java.util.List;
import java.util.NoSuchElementException;

@RestController
@Validated
@RequiredArgsConstructor
@Log4j2
public class CodeRepoController {
    private final CreateCodeRepoService createCodeRepoService;
    private final CodeRepoApiService codeRepoApiService;
    private final DeleteCodeRepoService deleteCodeRepoService;
    private final InactiveTokenService inactiveTokenService;

    private ResponseEntity<StatusDTO> buildCreateRepoErrorResponse(Exception e) {
        Throwable rootCause = e;
        while (rootCause.getCause() != null) {
            rootCause = rootCause.getCause();
        }
        String message = rootCause.getMessage();
        boolean repoAlreadyExists = message != null && message.toLowerCase().contains("already exists");
        if (repoAlreadyExists) {
            return new ResponseEntity<>(new StatusDTO("Repository already exists."), HttpStatus.CONFLICT);
        }
        return new ResponseEntity<>(
                new StatusDTO("Error during repository import. Please contact administrator."),
                HttpStatus.BAD_REQUEST
        );
    }

    @PreAuthorize("hasAuthority('USER')")
    @PostMapping(value= "/api/v1/coderepo/create/gitlab")
    public ResponseEntity<StatusDTO> createCodeRepoGitlab(@Valid @RequestBody CreateCodeRepoRequestDto createCodeRepoRequestDto, Principal principal){
        try {
            createCodeRepoService.createCodeRepo(createCodeRepoRequestDto, CodeRepo.RepoType.GITLAB).block();
            return new ResponseEntity<>(new StatusDTO("ok"), HttpStatus.CREATED);
        } catch (Exception e){
            log.error("[CodeRepo] Error creating CodeRepo {} by {}: {}", createCodeRepoRequestDto.getName(), principal.getName(), e.getMessage());
            return buildCreateRepoErrorResponse(e);
        }
    }
    @PreAuthorize("hasAuthority('USER')")
    @PostMapping(value= "/api/v1/coderepo/create/github")
    public ResponseEntity<StatusDTO> createCodeRepoGitHub(@Valid @RequestBody CreateCodeRepoRequestDto createCodeRepoRequestDto, Principal principal){
        try {
            createCodeRepoService.createCodeRepo(createCodeRepoRequestDto, CodeRepo.RepoType.GITHUB).block();
            return new ResponseEntity<>(new StatusDTO("ok"), HttpStatus.CREATED);
        } catch (Exception e){
            log.error("[CodeRepo] Error creating CodeRepo {} by {}: {}", createCodeRepoRequestDto.getName(), principal.getName(), e.getMessage());
            return buildCreateRepoErrorResponse(e);
        }
    }

    @PreAuthorize("hasAuthority('USER')")
    @PostMapping(value= "/api/v1/coderepo/create/gitea")
    public ResponseEntity<StatusDTO> createCodeRepoGitea(@Valid @RequestBody CreateCodeRepoRequestDto createCodeRepoRequestDto, Principal principal){
        try {
            createCodeRepoService.createCodeRepo(createCodeRepoRequestDto, CodeRepo.RepoType.GITEA).block();
            return new ResponseEntity<>(new StatusDTO("ok"), HttpStatus.CREATED);
        } catch (Exception e){
            log.error("[CodeRepo] Error creating CodeRepo {} by {}: {}", createCodeRepoRequestDto.getName(), principal.getName(), e.getMessage());
            return buildCreateRepoErrorResponse(e);
        }
    }

    @PreAuthorize("hasAuthority('USER')")
    @PostMapping(value= "/api/v1/coderepo/create/bitbucket")
    public ResponseEntity<StatusDTO> createCodeRepoBitbucket(@Valid @RequestBody CreateCodeRepoRequestDto createCodeRepoRequestDto, Principal principal){
        try {
            createCodeRepoService.createCodeRepo(createCodeRepoRequestDto, CodeRepo.RepoType.BITBUCKET).block();
            return new ResponseEntity<>(new StatusDTO("ok"), HttpStatus.CREATED);
        } catch (Exception e){
            log.error("[CodeRepo] Error creating CodeRepo {} by {}: {}", createCodeRepoRequestDto.getName(), principal.getName(), e.getMessage());
            return buildCreateRepoErrorResponse(e);
        }
    }

    @PreAuthorize("hasAuthority('USER')")
    @GetMapping(value= "/api/v1/coderepo")
    public ResponseEntity<List<GetCodeReposResponseDto>> getRepos(Principal principal){
        try {
            return new ResponseEntity<>(codeRepoApiService.getRepos(principal), HttpStatus.OK);
        } catch (Exception e){
            return new ResponseEntity<>( HttpStatus.BAD_REQUEST);
        }
    }

    @PreAuthorize("hasAuthority('USER')")
    @GetMapping(value = "/api/v1/coderepo/paged")
    public ResponseEntity<Page<GetCodeReposResponseDto>> getReposPaged(
            Principal principal,
            Pageable pageable,
            @RequestParam(name = "search", required = false) String search) {
        try {
            return new ResponseEntity<>(codeRepoApiService.getRepos(principal, pageable, search), HttpStatus.OK);
        } catch (Exception e) {
            return new ResponseEntity<>(HttpStatus.BAD_REQUEST);
        }
    }

    @PreAuthorize("hasAuthority('USER')")
    @GetMapping(value= "/api/v1/coderepo/{id}")
    public ResponseEntity<CodeRepo> getCodeRepo(@PathVariable(name = "id")Long id, Principal principal){
        try {
            return new ResponseEntity<>(codeRepoApiService.getRepo(id, principal), HttpStatus.OK);
        } catch (Exception e){
            return new ResponseEntity<>( HttpStatus.BAD_REQUEST);
        }
    }

    @PreAuthorize("hasAuthority('USER')")
    @GetMapping(value= "/api/v1/coderepo/team/{id}")
    public ResponseEntity<List<GetCodeReposResponseDto>> getCodeReposByTeam(@PathVariable(name = "id")Long id, Principal principal){
        try {
            return new ResponseEntity<>(codeRepoApiService.getReposByTeam(id, principal), HttpStatus.OK);
        } catch (Exception e){
            return new ResponseEntity<>( HttpStatus.BAD_REQUEST);
        }
    }

    @PreAuthorize("hasAuthority('USER')")
    @GetMapping(value = "/api/v1/coderepo/{id}/sast-llm-progress")
    public ResponseEntity<SastLlmProgressDto> sastLlmProgress(@PathVariable("id") Long id, Principal principal) {
        try {
            return new ResponseEntity<>(codeRepoApiService.sastLlmProgress(id, principal), HttpStatus.OK);
        } catch (Exception e) {
            log.error("[CodeRepo] Error reading SAST LLM progress for {}", id);
            return new ResponseEntity<>(HttpStatus.BAD_REQUEST);
        }
    }

    @PreAuthorize("hasAuthority('USER')")
    @GetMapping(value = "/api/v1/coderepo/{id}/llm-progress")
    public ResponseEntity<SastLlmProgressDto> llmProgress(@PathVariable("id") Long id,
                                                          @RequestParam(name = "source", required = false) String source,
                                                          Principal principal) {
        try {
            return new ResponseEntity<>(codeRepoApiService.llmProgress(id, source, principal), HttpStatus.OK);
        } catch (Exception e) {
            log.error("[CodeRepo] Error reading LLM progress for {}", id);
            return new ResponseEntity<>(HttpStatus.BAD_REQUEST);
        }
    }

    @PreAuthorize("hasAuthority('USER')")
    @GetMapping(value= "/api/v1/coderepo/{id}/run")
    public ResponseEntity<StatusDTO> runScan(@PathVariable("id") Long id, Principal principal){
        try {
            boolean queued = codeRepoApiService.runScan(id, principal);
            return new ResponseEntity<>(new StatusDTO(queued ? "queued" : "ok"), HttpStatus.OK);
        } catch (Exception e){
            log.error("[CodeRepo] Error Running scan for {}", id);
            return new ResponseEntity<>(new StatusDTO("Not ok"), HttpStatus.BAD_REQUEST);
        }
    }

    @PreAuthorize("hasAuthority('USER')")
    @PostMapping(value= "/api/v1/coderepo/{id}/evaluate-llm")
    public ResponseEntity<StatusDTO> runLlmEvaluation(
            @PathVariable("id") Long id,
            @Valid @RequestBody EvaluateLlmRequestDto request,
            Principal principal){
        try {
            boolean queued = codeRepoApiService.runLlmEvaluation(id, request.getSource(), principal);
            return new ResponseEntity<>(new StatusDTO(queued ? "queued" : "ok"), HttpStatus.OK);
        } catch (IllegalArgumentException e) {
            log.warn("[CodeRepo] Invalid LLM evaluation source for {}: {}", id, e.getMessage());
            return new ResponseEntity<>(new StatusDTO(e.getMessage()), HttpStatus.BAD_REQUEST);
        } catch (Exception e){
            log.error("[CodeRepo] Error running LLM evaluation for {}", id);
            return new ResponseEntity<>(new StatusDTO("Not ok"), HttpStatus.BAD_REQUEST);
        }
    }

    @PreAuthorize("hasAuthority('USER')")
    @GetMapping(value= "/api/v1/coderepo/{id}/git-branches")
    public ResponseEntity<List<String>> getGitBranches(@PathVariable("id") Long id, Principal principal){
        try {
            return new ResponseEntity<>(codeRepoApiService.getRemoteBranches(id, principal), HttpStatus.OK);
        } catch (Exception e){
            log.error("[CodeRepo] Error listing remote branches for {}", id);
            return new ResponseEntity<>(HttpStatus.BAD_REQUEST);
        }
    }

    @PreAuthorize("hasAuthority('USER')")
    @PostMapping(value = "/api/v1/coderepo/{id}/scan/sbom", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<StatusDTO> uploadSbomAndScan(
            @PathVariable("id") Long id,
            @RequestPart("file") MultipartFile file,
            @RequestParam(value = "branch", required = false) String branch,
            Principal principal) {
        try {
            codeRepoApiService.runScanFromUploadedSbom(id, file, branch, principal);
            return new ResponseEntity<>(new StatusDTO("ok"), HttpStatus.ACCEPTED);
        } catch (ScanThrottledException e) {
            log.warn("[CodeRepo] SBOM upload throttled for repo {}: {}", id, e.getMessage());
            return new ResponseEntity<>(new StatusDTO(e.getMessage()), HttpStatus.TOO_MANY_REQUESTS);
        } catch (IllegalArgumentException e) {
            log.warn("[CodeRepo] Invalid SBOM upload for {}: {}", id, e.getMessage());
            return new ResponseEntity<>(new StatusDTO(e.getMessage()), HttpStatus.BAD_REQUEST);
        } catch (NoSuchElementException e) {
            return new ResponseEntity<>(new StatusDTO("Repository not found"), HttpStatus.NOT_FOUND);
        } catch (Exception e) {
            log.error("[CodeRepo] SBOM upload failed for {}: {}", id, e.getMessage(), e);
            return new ResponseEntity<>(new StatusDTO("Not ok"), HttpStatus.BAD_REQUEST);
        }
    }

    @PreAuthorize("hasAuthority('USER')")
    @PostMapping(value= "/api/v1/coderepo/{id}/run/branch")
    public ResponseEntity<StatusDTO> runScanForBranch(@PathVariable("id") Long id, @Valid @RequestBody RunScanBranchRequestDto request, Principal principal){
        try {
            boolean queued = codeRepoApiService.runScanForBranch(id, request.getBranchName(), principal);
            return new ResponseEntity<>(new StatusDTO(queued ? "queued" : "ok"), HttpStatus.OK);
        } catch (Exception e){
            log.error("[CodeRepo] Error running scan for branch {} on repo {}", request.getBranchName(), id);
            return new ResponseEntity<>(new StatusDTO("Not ok"), HttpStatus.BAD_REQUEST);
        }
    }
    @PreAuthorize("hasAuthority('TEAM_MANAGER')")
    @PutMapping(value = "/api/v1/coderepo/{id}/team")
    public ResponseEntity<StatusDTO> changeTeam(
            @PathVariable("id") Long id,
            @Valid @RequestBody ChangeTeamRequestDto request,
            Principal principal) {
        try {
            codeRepoApiService.changeTeam(id, request.getNewTeamId(), principal);
            return new ResponseEntity<>(new StatusDTO("Team changed successfully"), HttpStatus.OK);
        } catch (UnauthorizedException e) {
            log.error("[CodeRepo] Unauthorized attempt to change team for repo {} by {}", id, principal.getName());
            return new ResponseEntity<>(new StatusDTO("Unauthorized"), HttpStatus.FORBIDDEN);
        } catch (TeamNotFoundException | CodeRepoNotFoundException e) {
            log.error("[CodeRepo] Resource not found while changing team for repo {} by {}: {}",
                    id, principal.getName(), e.getMessage());
            return new ResponseEntity<>(new StatusDTO(e.getMessage()), HttpStatus.NOT_FOUND);
        } catch (IllegalArgumentException e) {
            log.error("[CodeRepo] Invalid request while changing team for repo {} by {}: {}",
                    id, principal.getName(), e.getMessage());
            return new ResponseEntity<>(new StatusDTO(e.getMessage()), HttpStatus.BAD_REQUEST);
        } catch (Exception e) {
            log.error("[CodeRepo] Error changing team for repo {} by {}: {}",
                    id, principal.getName(), e.getMessage());
            return new ResponseEntity<>(new StatusDTO("Internal server error"), HttpStatus.INTERNAL_SERVER_ERROR);
        }
    }

    @PreAuthorize("hasAnyAuthority('ADMIN','TEAM_MANAGER')")
    @PutMapping(value = "/api/v1/coderepo/bulk/change-team")
    public ResponseEntity<StatusDTO> bulkChangeTeam(@Valid @RequestBody BulkChangeTeamRequestDto request, Principal principal) {
        try {
            codeRepoApiService.bulkChangeTeam(request.getRepositoryIds(), request.getNewTeamId(), principal);
            return ResponseEntity.ok(new StatusDTO("Repositories successfully moved to the new team."));
        } catch (UnauthorizedException e) {
            log.error("[CodeRepo] Unauthorized bulk team change attempt by {} (repositories {}, target team id={})",
                    principal.getName(), request.getRepositoryIds(), request.getNewTeamId());
            return new ResponseEntity<>(new StatusDTO("Unauthorized"), HttpStatus.FORBIDDEN);
        } catch (TeamNotFoundException | CodeRepoNotFoundException e) {
            log.error("[CodeRepo] Resource not found during bulk team change by {} (repositories {}, target team id={}): {}",
                    principal.getName(), request.getRepositoryIds(), request.getNewTeamId(), e.getMessage());
            return new ResponseEntity<>(new StatusDTO(e.getMessage()), HttpStatus.NOT_FOUND);
        } catch (Exception e) {
            log.error("[CodeRepo] Error during bulk team change by {} (repositories {}, target team id={}): {}",
                    principal.getName(), request.getRepositoryIds(), request.getNewTeamId(), e.getMessage());
            return new ResponseEntity<>(new StatusDTO(e.getMessage()), HttpStatus.BAD_REQUEST);
        }
    }

    @PreAuthorize("hasAnyAuthority('ADMIN','TEAM_MANAGER')")
    @PostMapping(value = "/api/v1/coderepo/bulk/change-token")
    public ResponseEntity<StatusDTO> bulkChangeToken(@Valid @RequestBody BulkChangeTokenRequestDto request, Principal principal) {
        try {
            codeRepoApiService.bulkChangeAccessToken(request.getRepositoryIds(), request.getAccessToken(), principal);
            return ResponseEntity.ok(new StatusDTO("Access token updated for selected repositories."));
        } catch (Exception e) {
            log.error("[CodeRepo] Error during bulk token change by {}: {}", principal.getName(), e.getMessage());
            return new ResponseEntity<>(new StatusDTO("Error during access token update."), HttpStatus.BAD_REQUEST);
        }
    }

    @PreAuthorize("hasAnyAuthority('ADMIN','TEAM_MANAGER')")
    @PostMapping(value = "/api/v1/coderepo/{id}/change-token")
    public ResponseEntity<StatusDTO> changeToken(
            @PathVariable("id") Long id,
            @Valid @RequestBody ChangeAccessTokenRequestDto request,
            Principal principal) {
        try {
            codeRepoApiService.changeAccessToken(id, request.getAccessToken(), principal);
            return ResponseEntity.ok(new StatusDTO("Access token updated for repository."));
        } catch (AccessTokenVerificationException e) {
            log.warn("[CodeRepo] Token change for repo {} by {} rejected: {}", id, principal.getName(), e.getMessage());
            return new ResponseEntity<>(new StatusDTO(e.getMessage()), HttpStatus.BAD_REQUEST);
        } catch (Exception e) {
            log.error("[CodeRepo] Error during token change for repo {} by {}: {}", id, principal.getName(), e.getMessage());
            return new ResponseEntity<>(new StatusDTO("Error during access token update."), HttpStatus.BAD_REQUEST);
        }
    }

    @PreAuthorize("hasAuthority('ADMIN')")
    @PostMapping(value = "/api/v1/coderepo/admin/inactive-tokens/check")
    public ResponseEntity<InactiveTokenCheckStatusDto> startInactiveTokenCheck(Principal principal) {
        log.info("[CodeRepo] Inactive access token check requested by {}", principal.getName());
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(inactiveTokenService.startCheck(principal.getName()));
    }

    @PreAuthorize("hasAuthority('ADMIN')")
    @GetMapping(value = "/api/v1/coderepo/admin/inactive-tokens/status")
    public ResponseEntity<InactiveTokenCheckStatusDto> getInactiveTokenCheckStatus() {
        return ResponseEntity.ok(inactiveTokenService.getStatus());
    }

    @PreAuthorize("hasAnyAuthority('ADMIN','TEAM_MANAGER')")
    @PutMapping(value = "/api/v1/coderepo/{id}/rename")
    public ResponseEntity<StatusDTO> renameCodeRepo(
            @PathVariable("id") Long id,
            @Valid @RequestBody RenameCodeRepoRequestDto request,
            Principal principal) {
        try {
            codeRepoApiService.renameCodeRepo(id, request.getNewName(), principal);
            return ResponseEntity.ok(new StatusDTO("Repository renamed."));
        } catch (Exception e) {
            log.error("[CodeRepo] Rename failed for id {} by {}: {}", id, principal.getName(), e.getMessage());
            return new ResponseEntity<>(new StatusDTO(e.getMessage()), HttpStatus.BAD_REQUEST);
        }
    }

    @PreAuthorize("hasAuthority('ADMIN')")
    @PostMapping(value = "/api/v1/coderepo/bulk/delete")
    public ResponseEntity<StatusDTO> bulkDeleteRepos(@Valid @RequestBody BulkDeleteReposRequestDto request, Principal principal) {
        try {
            deleteCodeRepoService.deleteRepos(request.getRepositoryIds(), principal);
            return ResponseEntity.ok(new StatusDTO("Selected repositories deleted."));
        } catch (UnauthorizedException e) {
            log.error("[CodeRepo] Unauthorized bulk delete by {}", principal.getName());
            return new ResponseEntity<>(new StatusDTO("Unauthorized"), HttpStatus.FORBIDDEN);
        } catch (CodeRepoNotFoundException e) {
            log.error("[CodeRepo] Bulk delete by {} failed: {}", principal.getName(), e.getMessage());
            return new ResponseEntity<>(new StatusDTO(e.getMessage()), HttpStatus.NOT_FOUND);
        } catch (Exception e) {
            log.error("[CodeRepo] Bulk delete by {} failed: {}", principal.getName(), e.getMessage());
            return new ResponseEntity<>(new StatusDTO("Internal server error"), HttpStatus.INTERNAL_SERVER_ERROR);
        }
    }

    @PreAuthorize("hasAuthority('ADMIN')")
    @DeleteMapping(value = "/api/v1/coderepo/{id}")
    public ResponseEntity<StatusDTO> deleteCodeRepo(@PathVariable("id") Long id, Principal principal) {
        try {
            deleteCodeRepoService.deleteRepo(id, principal);
            return ResponseEntity.ok(new StatusDTO("Repository deleted."));
        } catch (UnauthorizedException e) {
            log.error("[CodeRepo] Unauthorized delete attempt for {} by {}", id, principal.getName());
            return new ResponseEntity<>(new StatusDTO("Unauthorized"), HttpStatus.FORBIDDEN);
        } catch (CodeRepoNotFoundException e) {
            log.error("[CodeRepo] Repository not found for delete {} by {}", id, principal.getName());
            return new ResponseEntity<>(new StatusDTO(e.getMessage()), HttpStatus.NOT_FOUND);
        } catch (Exception e) {
            log.error("[CodeRepo] Delete failed for id {} by {}: {}", id, principal.getName(), e.getMessage());
            return new ResponseEntity<>(new StatusDTO("Internal server error"), HttpStatus.INTERNAL_SERVER_ERROR);
        }
    }

    @PreAuthorize("hasAuthority('USER')")
    @PostMapping(value = "/api/v1/coderepo/run-orch")
    public ResponseEntity<String> runRepoScan(@RequestHeader("X-API-KEY") String apiKey, @Valid @RequestBody RunOrchRequestDto requestDto) {
        try {
            String repoUrl = requestDto.getRepoUrl();
            Long teamId = requestDto.getTeamId();
            String branch = requestDto.getBranch();
            String domain = requestDto.getDomain();

            if (!codeRepoApiService.isRepoInTeamByRemoteId(repoUrl, teamId)) {
                String errorMessage = String.format("The repository with URL '%s' does not belong to the team with ID '%d'.", repoUrl, teamId);
                return new ResponseEntity<>(errorMessage, HttpStatus.FORBIDDEN);
            }

            if (!codeRepoApiService.isValidApiKey(apiKey, repoUrl)) {
                String errorMessage = String.format("The provided API key is invalid for the repository with URL '%s'.", repoUrl);
                return new ResponseEntity<>(errorMessage, HttpStatus.UNAUTHORIZED);
            }

            String scanDetails = codeRepoApiService.runScan(repoUrl, branch, domain);

            return new ResponseEntity<>(scanDetails, HttpStatus.OK);
        } catch (Exception e){
            return new ResponseEntity<>(null, HttpStatus.BAD_REQUEST);
        }
    }
}
