package com.kilogram.backendcore.listener;

import com.kilogram.backendcore.entity.Notification.NotificationType;
import com.kilogram.backendcore.event.NotificationRequestedEvent;
import com.kilogram.backendcore.service.NotificationService;
import org.junit.jupiter.api.Test;
import org.springframework.scheduling.annotation.Async;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.lang.reflect.Method;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class NotificationRequestedListenerTest {

    private Method handler() throws Exception {
        return NotificationRequestedListener.class.getMethod("onNotificationRequested", NotificationRequestedEvent.class);
    }

    @Test
    void isAsyncOnNotificationExecutor() throws Exception {
        Async async = handler().getAnnotation(Async.class);
        assertNotNull(async);
        assertEquals("notificationExecutor", async.value());
    }

    @Test
    void isAfterCommitListener() throws Exception {
        TransactionalEventListener l = handler().getAnnotation(TransactionalEventListener.class);
        assertNotNull(l);
        assertEquals(TransactionPhase.AFTER_COMMIT, l.phase());
    }

    @Test
    void delegatesToCreateAndSend() {
        NotificationService service = mock(NotificationService.class);
        new NotificationRequestedListener(service).onNotificationRequested(
                new NotificationRequestedEvent("alice", "bob", NotificationType.LIKE, "p1"));
        verify(service).createAndSend("alice", "bob", NotificationType.LIKE, "p1");
    }

    @Test
    void failureIsSwallowed() {
        NotificationService service = mock(NotificationService.class);
        doThrow(new RuntimeException("boom")).when(service).createAndSend(any(), any(), any(), any());
        assertDoesNotThrow(() -> new NotificationRequestedListener(service).onNotificationRequested(
                new NotificationRequestedEvent("alice", "bob", NotificationType.COMMENT, "p1")));
    }
}
