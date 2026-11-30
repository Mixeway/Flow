package io.mixeway.mixewayflowapi.domain.finding;

import io.mixeway.mixewayflowapi.db.entity.Finding;
import io.mixeway.mixewayflowapi.db.entity.FindingEvent;
import io.mixeway.mixewayflowapi.db.repository.FindingEventRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Keeps the history of finding statuses. A finding publishes its status changes when it is saved, so every
 * path that changes a status through the finding ends up here.
 */
@Component
@RequiredArgsConstructor
public class FindingEventRecorder {

    private final FindingEventRepository findingEventRepository;

    @EventListener
    public void onStatusChange(Finding.StatusChange change) {
        findingEventRepository.save(FindingEvent.of(change));
    }
}
