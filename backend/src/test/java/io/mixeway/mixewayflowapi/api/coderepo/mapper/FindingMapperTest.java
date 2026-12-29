package io.mixeway.mixewayflowapi.api.coderepo.mapper;

import io.mixeway.mixewayflowapi.api.coderepo.dto.VulnsResponseDto;
import io.mixeway.mixewayflowapi.api.teamfindings.dto.TeamVulnsResponseDto;
import io.mixeway.mixewayflowapi.api.teamfindings.mapper.TeamFindingMapper;
import io.mixeway.mixewayflowapi.db.entity.Finding;
import io.mixeway.mixewayflowapi.db.entity.Vulnerability;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

/** The finding lists carry the scanner's severity of an assessed secret and what the AI found it to be. */
class FindingMapperTest {

    private Finding secret() {
        Finding finding = new Finding(mock(Vulnerability.class), null, null, null, null, "e", "a.env:3",
                Finding.Severity.CRITICAL, Finding.Source.SECRETS);
        ReflectionTestUtils.setField(finding, "insertedDate", LocalDateTime.now());
        ReflectionTestUtils.setField(finding, "updatedDate", LocalDateTime.now());
        return finding;
    }

    private Finding assessedSecret() {
        Finding finding = secret();
        finding.adjustSeverity(Finding.Severity.HIGH);
        finding.setAiAssessment(Finding.AiVerificationGrade.TRUE_POSITIVE, 0.85, "r", "rec", "TEST_CREDENTIAL");
        return finding;
    }

    @Test
    void assessedSecretCarriesScannerSeverityAndClassification() {
        VulnsResponseDto dto = FindingMapper.mapToDto(assessedSecret());

        assertEquals("HIGH", dto.getSeverity());
        assertEquals("CRITICAL", dto.getOriginalSeverity());
        assertEquals("TEST_CREDENTIAL", dto.getAiClassification());
        assertFalse(dto.isAiOverriddenByUser());
    }

    @Test
    void unchangedFindingHasNoOriginalSeverity() {
        VulnsResponseDto dto = FindingMapper.mapToDto(secret());

        assertNull(dto.getOriginalSeverity());
        assertNull(dto.getAiClassification());
    }

    @Test
    void teamListCarriesTheSameFields() {
        Finding overridden = assessedSecret();
        overridden.overrideAi();

        List<TeamVulnsResponseDto> dtos = TeamFindingMapper.mapToDtoList(List.of(assessedSecret(), overridden));

        assertEquals("CRITICAL", dtos.get(0).getOriginalSeverity());
        assertEquals("TEST_CREDENTIAL", dtos.get(0).getAiClassification());
        assertFalse(dtos.get(0).isAiOverriddenByUser());
        assertNull(dtos.get(1).getOriginalSeverity());
        assertTrue(dtos.get(1).isAiOverriddenByUser());
    }
}
