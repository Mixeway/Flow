package io.mixeway.mixewayflowapi.api.repositoryprovider.service;

import io.mixeway.mixewayflowapi.api.repositoryprovider.dto.CreateProviderRequestDto;
import io.mixeway.mixewayflowapi.db.entity.RepositoryProvider;
import io.mixeway.mixewayflowapi.db.entity.Team;
import io.mixeway.mixewayflowapi.db.repository.RepositoryProviderRepository;
import io.mixeway.mixewayflowapi.domain.team.FindTeamService;
import io.mixeway.mixewayflowapi.integrations.repo.service.ProviderSyncSchedule;
import io.mixeway.mixewayflowapi.integrations.repo.service.RepositorySyncService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

@Service
@RequiredArgsConstructor
public class RepositoryProviderService {

    private final RepositoryProviderRepository providerRepository;
    private final FindTeamService findTeamService;
    private final RepositorySyncService repositorySyncService;
    private final RepositoryProviderRepository repositoryProviderRepository;

    @Transactional
    public void createProvider(CreateProviderRequestDto dto) {
        if (providerRepository.existsByApiUrl(dto.getApiUrl())) {
            throw new IllegalArgumentException("A repository provider with the URL '" + dto.getApiUrl() + "' already exists.");
        }
        Team defaultTeam = findTeamService.findById(dto.getDefaultTeamId())
                .orElseThrow(() -> new RuntimeException("Default team not found"));

        RepositoryProvider provider = new RepositoryProvider();
        provider.setProviderType(dto.getProviderType());
        provider.setApiUrl(dto.getApiUrl());
        provider.setEncryptedAccessToken(dto.getAccessToken());
        provider.setDefaultTeam(defaultTeam);
        provider.setSyncIntervalHours(resolveSyncInterval(dto.getSyncIntervalHours()));

        RepositoryProvider savedProvider = providerRepository.save(provider);

        // Trigger initial sync asynchronously
        repositorySyncService.syncProvider(savedProvider);
    }

    public List<RepositoryProvider> findAll(String search) {
        String normalizedSearch = search == null ? "" : search.trim();
        return repositoryProviderRepository.findAllBySearch(normalizedSearch);
    }

    @Transactional
    public RepositoryProvider updateSyncInterval(Long id, Integer syncIntervalHours) {
        RepositoryProvider provider = providerRepository.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Repository provider not found"));
        provider.setSyncIntervalHours(resolveSyncInterval(syncIntervalHours));
        return providerRepository.save(provider);
    }

    private static int resolveSyncInterval(Integer syncIntervalHours) {
        int hours = syncIntervalHours == null ? ProviderSyncSchedule.DEFAULT_HOURS : syncIntervalHours;
        if (!ProviderSyncSchedule.isAllowed(hours)) {
            throw new IllegalArgumentException(
                    "Sync interval must be manual (0) or one of 1, 6, 12, 24, 72, 168 hours");
        }
        return hours;
    }
}