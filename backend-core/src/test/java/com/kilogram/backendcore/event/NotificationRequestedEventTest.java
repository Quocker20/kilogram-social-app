package com.kilogram.backendcore.event;

import com.kilogram.backendcore.entity.Notification.NotificationType;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class NotificationRequestedEventTest {

    @Test
    void carriesActorRecipientTypeAndPost() {
        NotificationType type = NotificationType.values()[0];
        NotificationRequestedEvent e = new NotificationRequestedEvent("alice", "bob", type, "post-1");
        assertEquals("alice", e.actorUsername());
        assertEquals("bob", e.recipientUsername());
        assertEquals(type, e.type());
        assertEquals("post-1", e.postId());
    }
}
