package com.kilogram.backendcore.listener;

import com.kilogram.backendcore.event.NotificationRequestedEvent;
import com.kilogram.backendcore.service.NotificationService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Creates and pushes a single notification (LIKE / COMMENT) once the business transaction that
 * requested it has committed. Runs on {@code notificationExecutor}, so a notification failure can
 * never roll back or slow down the like / comment itself.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class NotificationRequestedListener {

    private final NotificationService notificationService;

    @Async("notificationExecutor")
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onNotificationRequested(NotificationRequestedEvent event) {
        try {
            notificationService.createAndSend(
                    event.actorUsername(), event.recipientUsername(), event.type(), event.postId());
        } catch (Exception e) {
            log.warn("Failed to create {} notification {} -> {}: {}",
                    event.type(), event.actorUsername(), event.recipientUsername(), e.getMessage());
        }
    }
}
