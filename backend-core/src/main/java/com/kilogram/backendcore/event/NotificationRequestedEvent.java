package com.kilogram.backendcore.event;

import com.kilogram.backendcore.entity.Notification.NotificationType;

/**
 * Published (inside the business transaction) when a notification should be created for a recipient.
 * Handled after commit and asynchronously, so a notification failure can never roll back the action.
 */
public record NotificationRequestedEvent(String actorUsername,
                                         String recipientUsername,
                                         NotificationType type,
                                         String postId) {}
