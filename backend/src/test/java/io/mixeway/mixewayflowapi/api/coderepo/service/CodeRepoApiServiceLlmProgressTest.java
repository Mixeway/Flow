package io.mixeway.mixewayflowapi.api.coderepo.service;

import io.mixeway.mixewayflowapi.api.coderepo.dto.SastLlmProgressDto;
import io.mixeway.mixewayflowapi.db.entity.CodeRepo;
import io.mixeway.mixewayflowapi.db.entity.Finding;
import io.mixeway.mixewayflowapi.domain.coderepo.FindCodeRepoService;
import io.mixeway.mixewayflowapi.integrations.scanner.sast.service.SastLlmProgress;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;

import java.security.Principal;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class CodeRepoApiServiceLlmProgressTest {

    private final Principal principal = () -> "user";

    @Mock
    private FindCodeRepoService findCodeRepoService;
    @Spy
    private SastLlmProgress progress = new SastLlmProgress();
    @InjectMocks
    private CodeRepoApiService service;

    @BeforeEach
    void analysesInProgress() {
        CodeRepo repo = mock(CodeRepo.class);
        lenient().when(repo.getId()).thenReturn(5L);
        when(findCodeRepoService.findById(5L, principal)).thenReturn(repo);
        progress.begin(5L, Finding.Source.SAST, 2);
        progress.begin(5L, Finding.Source.SECRETS, 7);
    }

    @Test
    void reportsTheAskedSourceAndSastByDefault() {
        assertEquals(7, service.llmProgress(5L, "secrets", principal).total());
        assertEquals(2, service.llmProgress(5L, "SAST", principal).total());
        assertEquals(new SastLlmProgressDto(true, "ANALYZING", 0, 2), service.llmProgress(5L, null, principal));
        assertEquals(2, service.sastLlmProgress(5L, principal).total());
    }

    @Test
    void rejectsAnUnknownSource() {
        assertThrows(IllegalArgumentException.class, () -> service.llmProgress(5L, "IAC", principal));
    }
}
