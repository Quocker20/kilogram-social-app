package com.kilogram.backendcore.service;

import com.kilogram.backendcore.dto.chat.ChatSendRequestDto;
import com.kilogram.backendcore.entity.Conversation;
import com.kilogram.backendcore.entity.Message;
import com.kilogram.backendcore.entity.User;
import com.kilogram.backendcore.exception.ForbiddenException;
import com.kilogram.backendcore.exception.NotFoundException;
import com.kilogram.backendcore.repository.ConversationRepository;
import com.kilogram.backendcore.repository.MessageRepository;
import com.kilogram.backendcore.repository.UserRepository;
import com.kilogram.backendcore.service.impl.ChatServiceImpl;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageRequest;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ChatServiceImplTest {

    @Mock ConversationRepository conversationRepository;
    @Mock MessageRepository messageRepository;
    @Mock UserRepository userRepository;
    @Mock SimpMessagingTemplate messagingTemplate;
    @InjectMocks ChatServiceImpl service;

    private final User alice = User.builder().id("a").username("alice").password("x").build();
    private final User bob = User.builder().id("b").username("bob").password("x").build();
    private final Conversation conversation = Conversation.builder().id("c1").user1(alice).user2(bob).build();

    @AfterEach
    void clearSync() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    private ChatSendRequestDto request() {
        ChatSendRequestDto dto = new ChatSendRequestDto();
        dto.setReceiverId("b");
        dto.setContent("hi");
        return dto;
    }

    private void stubSend() {
        when(userRepository.findByUsername("alice")).thenReturn(Optional.of(alice));
        when(userRepository.findById("b")).thenReturn(Optional.of(bob));
        when(conversationRepository.findConversationBetweenUsers("a", "b")).thenReturn(Optional.of(conversation));
        when(messageRepository.save(any())).thenAnswer(i -> i.getArgument(0));
    }

    @Test
    void locksConversationBeforeInsertingMessage() {
        stubSend();

        service.sendMessage("alice", request());

        InOrder order = inOrder(conversationRepository, messageRepository);
        order.verify(conversationRepository).lockById("c1");
        order.verify(messageRepository).save(any(Message.class));
    }

    @Test
    void pushesOnlyAfterCommit() {
        stubSend();
        TransactionSynchronizationManager.initSynchronization();

        service.sendMessage("alice", request());
        verify(messagingTemplate, never()).convertAndSendToUser(anyString(), anyString(), any());

        TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);
        verify(messagingTemplate, times(2)).convertAndSendToUser(anyString(), anyString(), any());
    }

    @Test
    void deactivatedReceiverIsNotFound() {
        User gone = User.builder().id("b").username("bob").password("x").isActive(false).build();
        when(userRepository.findByUsername("alice")).thenReturn(Optional.of(alice));
        when(userRepository.findById("b")).thenReturn(Optional.of(gone));

        assertThrows(NotFoundException.class, () -> service.sendMessage("alice", request()));
        verifyNoInteractions(messageRepository);
    }

    @Test
    void unknownConversationIsNotFound() {
        when(userRepository.findByUsername("alice")).thenReturn(Optional.of(alice));
        when(conversationRepository.findById("nope")).thenReturn(Optional.empty());

        assertThrows(NotFoundException.class,
                () -> service.getConversationMessages("nope", "alice", PageRequest.of(0, 10)));
    }

    @Test
    void outsiderIsForbidden() {
        User eve = User.builder().id("e").username("eve").password("x").build();
        when(userRepository.findByUsername("eve")).thenReturn(Optional.of(eve));
        when(conversationRepository.findById("c1")).thenReturn(Optional.of(conversation));

        assertThrows(ForbiddenException.class,
                () -> service.getConversationMessages("c1", "eve", PageRequest.of(0, 10)));
    }
}
