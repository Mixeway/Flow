package io.mixeway.mixewayflowapi.api.admin.controller;

import io.mixeway.mixewayflowapi.api.admin.dto.*;
import io.mixeway.mixewayflowapi.api.admin.service.AdminApiService;
import io.mixeway.mixewayflowapi.db.entity.Settings;
import io.mixeway.mixewayflowapi.utils.StatusDTO;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequiredArgsConstructor
@Validated
@Log4j2
public class AdminController {
    private final AdminApiService adminApiService;

    @PreAuthorize("hasAuthority('ADMIN')")
    @PostMapping(value= "/api/v1/admin/settings/scaconfig")
    public ResponseEntity<StatusDTO> changeSCAConfig(@Valid @RequestBody ConfigScaRequestDto configScaRequestDto){
        try {
            adminApiService.scaConfig(configScaRequestDto);
            return new ResponseEntity<>(new StatusDTO("ok"), HttpStatus.OK);
        } catch (Exception e){
            log.error("[AdminSettings] Error changing SCA config {}",e.getLocalizedMessage());
            return new ResponseEntity<>(new StatusDTO("Not ok"), HttpStatus.BAD_REQUEST);
        }
    }

    @PreAuthorize("hasAuthority('ADMIN')")
    @PostMapping(value= "/api/v1/admin/settings/smtpconfig")
    public ResponseEntity<StatusDTO> changeSmtpConfig(@Valid @RequestBody ConfigSmtpRequestDto configSmtpRequestDto){
        try {
            adminApiService.smtpConfig(configSmtpRequestDto);
            return new ResponseEntity<>(new StatusDTO("ok"), HttpStatus.OK);
        } catch (Exception e){
            log.error("[AdminSettings] Error changing SMTP config {}",e.getLocalizedMessage());
            return new ResponseEntity<>(new StatusDTO("Not ok"), HttpStatus.BAD_REQUEST);
        }
    }

    @PreAuthorize("hasAuthority('ADMIN')")
    @PostMapping(value = "/api/v1/admin/settings/slaconfig")
    public ResponseEntity<StatusDTO> changeSlaConfig(@Valid @RequestBody SlaConfigDto slaConfigDto) {
        try {
            adminApiService.slaConfig(slaConfigDto);
            return new ResponseEntity<>(new StatusDTO("ok"), HttpStatus.OK);
        } catch (Exception e) {
            log.error("[AdminSettings] Error changing SLA config {}", e.getLocalizedMessage());
            return new ResponseEntity<>(new StatusDTO("Not ok"), HttpStatus.BAD_REQUEST);
        }
    }

    /**
     * Readable by any authenticated user: the finding lists render SLA status per row,
     * so they need the configured thresholds even when the user is not an admin.
     */
    @PreAuthorize("hasAuthority('USER')")
    @GetMapping(value = "/api/v1/settings/sla")
    public ResponseEntity<SlaConfigDto> getSlaConfig() {
        try {
            return new ResponseEntity<>(adminApiService.getSlaConfig(), HttpStatus.OK);
        } catch (Exception e) {
            log.error("[AdminSettings] Error getting SLA config {}", e.getLocalizedMessage());
            return new ResponseEntity<>(HttpStatus.BAD_REQUEST);
        }
    }

    @PreAuthorize("hasAuthority('ADMIN')")
    @GetMapping(value= "/api/v1/admin/settings")
    public ResponseEntity<Settings> getSettings(){
        try {
            return new ResponseEntity<>(adminApiService.get(), HttpStatus.OK);
        } catch (Exception e){
            log.error("[AdminSettings] Error Getting Settings {}",e.getLocalizedMessage());
            return new ResponseEntity<>( HttpStatus.BAD_REQUEST);
        }
    }
    @PreAuthorize("hasAuthority('ADMIN')")
    @PostMapping(value = "/api/v1/admin/settings/wizconfig")
    public ResponseEntity<StatusDTO> changeWizConfig(@Valid @RequestBody ConfigWizRequestDto configWizRequestDto) {
        try {
            adminApiService.wizConfig(configWizRequestDto);
            return new ResponseEntity<>(new StatusDTO("ok"), HttpStatus.OK);
        } catch (Exception e) {
            log.error("[AdminSettings] Error changing Wiz config {}", e.getLocalizedMessage());
            return new ResponseEntity<>(new StatusDTO("Not ok"), HttpStatus.BAD_REQUEST);
        }
    }
    @PreAuthorize("hasAuthority('ADMIN')")
    @PostMapping(value = "/api/v1/admin/settings/githubadvancedsecurityconfig")
    public ResponseEntity<StatusDTO> changeGithubAdvancedSecurityConfig(@Valid @RequestBody ConfigGithubAdvancedSecurityRequestDto configDto) {
        try {
            adminApiService.githubAdvancedSecurityConfig(configDto);
            return new ResponseEntity<>(new StatusDTO("ok"), HttpStatus.OK);
        } catch (Exception e) {
            log.error("[AdminSettings] Error changing GitHub Advanced Security config {}", e.getLocalizedMessage());
            return new ResponseEntity<>(new StatusDTO("Not ok"), HttpStatus.BAD_REQUEST);
        }
    }
    @PreAuthorize("hasAuthority('ADMIN')")
    @PostMapping(value = "/api/v1/admin/settings/llmconfig")
    public ResponseEntity<StatusDTO> changeLlmConfig(@Valid @RequestBody List<LlmSourceConfigDto> llmSources) {
        try {
            adminApiService.llmConfig(llmSources);
            return new ResponseEntity<>(new StatusDTO("ok"), HttpStatus.OK);
        } catch (Exception e) {
            log.error("[AdminSettings] Error changing LLM config {}", e.getLocalizedMessage());
            return new ResponseEntity<>(new StatusDTO("Not ok"), HttpStatus.BAD_REQUEST);
        }
    }

    @PreAuthorize("hasAuthority('ADMIN')")
    @PostMapping(value = "/api/v1/admin/settings/llmconfig/test")
    public ResponseEntity<LlmConnectivityResultDto> testLlmConnectivity(@RequestBody LlmSourceConfigDto request) {
        try {
            LlmConnectivityResultDto result = adminApiService.testLlmConnectivity(request);
            if (result.isOk()) {
                return new ResponseEntity<>(result, HttpStatus.OK);
            }
            log.error("[AdminSettings] LLM connectivity check failed for source={} url={}: {}",
                    request == null ? null : request.getSource(),
                    request == null ? null : request.getApiUrl(),
                    result.getMessage());
            return new ResponseEntity<>(result, HttpStatus.BAD_REQUEST);
        } catch (Exception e) {
            log.error("[AdminSettings] LLM connectivity check error {}", e.getLocalizedMessage());
            return new ResponseEntity<>(
                    LlmConnectivityResultDto.failure(e.getLocalizedMessage(), null, 0L),
                    HttpStatus.BAD_REQUEST);
        }
    }

    @PreAuthorize("hasAuthority('ADMIN')")
    @PostMapping(value = "/api/v1/admin/settings/other")
    public ResponseEntity<StatusDTO> changeOtherConfig(@Valid @RequestBody OtherConfigRequestDto otherConfigRequestDto) {
        try {
            adminApiService.otherConfig(otherConfigRequestDto);
            return new ResponseEntity<>(new StatusDTO("ok"), HttpStatus.OK);
        } catch (Exception e) {
            log.error("[AdminSettings] Error changing config {}", e.getLocalizedMessage());
            return new ResponseEntity<>(new StatusDTO("Not ok"), HttpStatus.BAD_REQUEST);
        }
    }

    @PreAuthorize("hasAuthority('TEAM_MANAGER')")
    @GetMapping(value = "/api/v1/admin/settings/additionalscannerconfig")
    public ResponseEntity<AdditionalScannerConfigDto> getAdditionalScannerConfig() {
        try {
            return new ResponseEntity<>(adminApiService.getAdditionalScannerConfig(), HttpStatus.OK);
        } catch (Exception e) {
            log.error("[AdminSettings] Error getting additional scanner configuration {}", e.getLocalizedMessage());
            return new ResponseEntity<>(HttpStatus.BAD_REQUEST);
        }
    }

    @PreAuthorize("hasAuthority('ADMIN')")
    @GetMapping(value = "/api/v1/admin/settings/wizenabled")
    public ResponseEntity<Boolean> isWizEnabled() {
        try {
            boolean wizEnabled = adminApiService.isWizEnabled();
            return new ResponseEntity<>(wizEnabled, HttpStatus.OK);
        } catch (Exception e) {
            log.error("[AdminSettings] Error checking if Wiz is enabled {}", e.getLocalizedMessage());
            return new ResponseEntity<>(HttpStatus.BAD_REQUEST);
        }
    }
}
