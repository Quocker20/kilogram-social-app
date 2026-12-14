package com.kilogram.backendcore.service;

import com.kilogram.backendcore.dto.request.UpdateProfileRequest;
import com.kilogram.backendcore.dto.response.UserResponse;
import com.kilogram.backendcore.entity.User;
import com.kilogram.backendcore.repository.UserRepository;
import com.kilogram.backendcore.service.impl.UserServiceImpl;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** WP-C / C3 (avatar flow in UserServiceImpl.updateProfile). */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class AvatarUpdateFlowTest {

    @Mock UserRepository userRepository;
    @Mock ImageService imageService;
    @Mock ImageCleanupService imageCleanupService;

    final PlatformTransactionManager ptm = mock(PlatformTransactionManager.class);
    @Spy TransactionTemplate transactionTemplate = new TransactionTemplate(ptm);

    @InjectMocks UserServiceImpl service;

    private static MockMultipartFile avatar() {
        return new MockMultipartFile("avatar", "a.png", "image/png", new byte[]{9, 9});
    }

    private static User userWithAvatar() {
        return User.builder().id("u1").username("alice").displayName("Alice")
                .avatarUrl("http://old/avatar").avatarPublicId("old-av").build();
    }

    private static boolean sameIds(Collection<String> actual, String... expected) {
        return new ArrayList<>(actual).equals(List.of(expected));
    }

    private static UpdateProfileRequest req() {
        return UpdateProfileRequest.builder().displayName("Alice B").bio("bio").build();
    }

    @Test
    void uploadsNewAvatarFirst_thenCommit_thenDeletesOldAsync() {
        User user = userWithAvatar();
        when(userRepository.findByUsername("alice")).thenReturn(Optional.of(user));
        when(userRepository.save(any(User.class))).thenAnswer(inv -> inv.getArgument(0));
        MockMultipartFile file = avatar();
        when(imageService.uploadImage(file)).thenReturn(Map.of("url", "http://new/avatar", "public_id", "new-av"));

        UserResponse r = service.updateProfile("alice", req(), file);

        assertThat(r.getAvatarUrl()).isEqualTo("http://new/avatar");
        assertThat(user.getAvatarPublicId()).isEqualTo("new-av");
        InOrder order = inOrder(imageService, ptm, imageCleanupService);
        order.verify(imageService).uploadImage(file);
        order.verify(ptm).getTransaction(any());
        order.verify(ptm).commit(any());
        order.verify(imageCleanupService).deleteAsync(argThat(c -> sameIds(c, "old-av")));
        verify(imageService, never()).deleteImage(anyString());
    }

    @Test
    void uploadFails_oldAvatarKept_nothingDeleted_noTransaction() {
        User user = userWithAvatar();
        when(userRepository.findByUsername("alice")).thenReturn(Optional.of(user));
        when(imageService.uploadImage(any())).thenThrow(new RuntimeException("cloudinary down"));

        assertThatThrownBy(() -> service.updateProfile("alice", req(), avatar()))
                .isInstanceOf(RuntimeException.class);

        assertThat(user.getAvatarUrl()).isEqualTo("http://old/avatar");
        assertThat(user.getAvatarPublicId()).isEqualTo("old-av");
        verify(imageService, never()).deleteImage(anyString());
        verify(imageCleanupService, never()).deleteAsync(any());
        verify(userRepository, never()).save(any());
    }

    @Test
    void commitFails_deletesNewAvatar_keepsOld() {
        User user = userWithAvatar();
        when(userRepository.findByUsername("alice")).thenReturn(Optional.of(user));
        when(userRepository.save(any(User.class))).thenAnswer(inv -> inv.getArgument(0));
        when(imageService.uploadImage(any())).thenReturn(Map.of("url", "http://new/avatar", "public_id", "new-av"));
        doThrow(new TransactionSystemException("commit failed")).when(ptm).commit(any());

        assertThatThrownBy(() -> service.updateProfile("alice", req(), avatar()))
                .isInstanceOf(TransactionSystemException.class);

        verify(imageCleanupService).deleteAsync(argThat(c -> sameIds(c, "new-av")));
        verify(imageCleanupService, never()).deleteAsync(argThat(c -> c.contains("old-av")));
        verify(imageService, never()).deleteImage(anyString());
    }

    @Test
    void saveFails_deletesNewAvatar() {
        User user = userWithAvatar();
        when(userRepository.findByUsername("alice")).thenReturn(Optional.of(user));
        when(userRepository.save(any(User.class))).thenThrow(new RuntimeException("db down"));
        when(imageService.uploadImage(any())).thenReturn(Map.of("url", "http://new/avatar", "public_id", "new-av"));

        assertThatThrownBy(() -> service.updateProfile("alice", req(), avatar()))
                .isInstanceOf(RuntimeException.class);

        verify(imageCleanupService).deleteAsync(argThat(c -> sameIds(c, "new-av")));
    }

    @Test
    void noAvatarFile_noCloudinaryCalls_profileStillSaved() {
        User user = userWithAvatar();
        when(userRepository.findByUsername("alice")).thenReturn(Optional.of(user));
        when(userRepository.save(any(User.class))).thenAnswer(inv -> inv.getArgument(0));

        UserResponse r = service.updateProfile("alice", req(), null);

        assertThat(r.getDisplayName()).isEqualTo("Alice B");
        verify(imageService, never()).uploadImage(any());
        verify(imageCleanupService, never()).deleteAsync(any());
    }

    @Test
    void firstAvatar_noOldToDelete() {
        User user = User.builder().id("u1").username("alice").displayName("Alice").build();
        when(userRepository.findByUsername("alice")).thenReturn(Optional.of(user));
        when(userRepository.save(any(User.class))).thenAnswer(inv -> inv.getArgument(0));
        when(imageService.uploadImage(any())).thenReturn(Map.of("url", "http://new/avatar", "public_id", "new-av"));

        service.updateProfile("alice", req(), avatar());

        verify(imageCleanupService, never()).deleteAsync(any());
    }
}
