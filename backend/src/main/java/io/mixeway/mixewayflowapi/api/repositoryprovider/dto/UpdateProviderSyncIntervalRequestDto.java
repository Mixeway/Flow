package io.mixeway.mixewayflowapi.api.repositoryprovider.dto;

import jakarta.validation.constraints.NotNull;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
public class UpdateProviderSyncIntervalRequestDto {

    @NotNull(message = "Sync interval must not be null")
    private Integer syncIntervalHours;
}
