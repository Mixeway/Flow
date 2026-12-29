package io.mixeway.mixewayflowapi.api.coderepo.mapper;

import io.mixeway.mixewayflowapi.api.coderepo.dto.GetFindingResponseDto;
import io.mixeway.mixewayflowapi.db.entity.Finding;
import io.mixeway.mixewayflowapi.api.coderepo.dto.VulnsResponseDto;
import io.mixeway.mixewayflowapi.integrations.scanner.sast.service.SastDeveloperFacingReasoning;

import java.util.List;
import java.util.stream.Collectors;

public class FindingMapper {

    public static VulnsResponseDto mapToDto(Finding finding) {
        VulnsResponseDto dto = new VulnsResponseDto();
        dto.setId(finding.getId());
        dto.setName(finding.getVulnerability().getName());
        dto.setLocation(finding.getLocation());
        dto.setSource(finding.getSource().name());
        dto.setSeverity(finding.getSeverity().name());
        dto.setStatus(finding.getStatus().name());
        dto.setInserted(finding.getInsertedDate().toString());
        dto.setLastSeen(finding.getUpdatedDate().toString());
        dto.setJiraTicketKey(finding.getJiraTicketKey());
        dto.setSuppressedUntil(finding.getSuppressedUntil() != null ? finding.getSuppressedUntil().toString() : null);
        dto.setAiVerificationGrade(finding.getAiVerificationGrade().name());
        dto.setAiVerificationConfidence(finding.getAiVerificationConfidence());
        dto.setOriginalSeverity(finding.getOriginalSeverity() != null ? finding.getOriginalSeverity().name() : null);
        dto.setAiClassification(finding.getAiClassification());
        dto.setAiOverriddenByUser(finding.isAiOverriddenByUser());
        return dto;
    }

    public static void mapAiVerificationDetails(GetFindingResponseDto dto, Finding finding) {
        String grade = finding.getAiVerificationGrade() == null ? null : finding.getAiVerificationGrade().name();
        dto.setAiVerificationReasoning(SastDeveloperFacingReasoning.forDisplay(finding.getAiVerificationReasoning()));
        dto.setAiVerificationRecommendation(SastDeveloperFacingReasoning.recommendationForDisplay(
                grade, finding.getAiVerificationRecommendation()));
    }

    public static List<VulnsResponseDto> mapToDtoList(List<Finding> findings) {
        return findings.stream()
                .map(FindingMapper::mapToDto)
                .collect(Collectors.toList());
    }
}
