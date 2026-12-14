package com.kilogram.backendcore.service;

import com.kilogram.backendcore.dto.response.PostResponse;
import com.kilogram.backendcore.entity.Post;
import com.kilogram.backendcore.entity.PostImage;
import com.kilogram.backendcore.entity.User;
import com.kilogram.backendcore.event.PostCreatedEvent;
import com.kilogram.backendcore.exception.ForbiddenException;
import com.kilogram.backendcore.exception.NotFoundException;
import com.kilogram.backendcore.repository.LikeRepository;
import com.kilogram.backendcore.repository.PostRepository;
import com.kilogram.backendcore.repository.UserRepository;
import com.kilogram.backendcore.service.ai.AiRecommendationClient;
import com.kilogram.backendcore.service.impl.PostServiceImpl;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionSystemException;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * WP-C / C3: Cloudinary calls must happen outside DB transactions, new image first,
 * old image deleted only after commit, compensation cleanup when anything fails before commit.
 * A real TransactionTemplate wraps a mocked PlatformTransactionManager so commit order is observable.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class PostServiceImageFlowTest {

    @Mock PostRepository postRepository;
    @Mock UserRepository userRepository;
    @Mock LikeRepository likeRepository;
    @Mock ImageService imageService;
    @Mock ImageCleanupService imageCleanupService;
    @Mock ApplicationEventPublisher eventPublisher;
    @Mock AiRecommendationClient aiRecommendationClient;

    final PlatformTransactionManager ptm = mock(PlatformTransactionManager.class);
    @Spy TransactionTemplate transactionTemplate = new TransactionTemplate(ptm);

    @InjectMocks PostServiceImpl service;

    private static MultipartFile file(String name) {
        return new MockMultipartFile("images", name, "image/jpeg", new byte[]{1, 2, 3});
    }

    private static MultipartFile emptyFile() {
        return new MockMultipartFile("images", "e.jpg", "image/jpeg", new byte[0]);
    }

    private static User user(String username) {
        return User.builder().id("u-" + username).username(username).displayName(username).build();
    }

    private static Post postWithImages(User owner, String... imageIds) {
        Post p = Post.builder().id("p1").user(owner).content("old").build();
        int i = 0;
        for (String id : imageIds) {
            p.addImage(PostImage.builder().id(id).imageUrl("http://old/" + id).publicId("pid-" + id).displayOrder(i++).build());
        }
        return p;
    }

    private static boolean sameIds(Collection<String> actual, String... expected) {
        return new ArrayList<>(actual).equals(List.of(expected));
    }

    private void stubUpload(String url, String publicId) {
        when(imageService.uploadImage(any())).thenReturn(Map.of("url", url, "public_id", publicId));
    }

    private void commitOkThenFail() {
        doNothing().doThrow(new TransactionSystemException("commit failed")).when(ptm).commit(any());
    }

    // ---------------------------------------------------------------- updatePost

    @Test
    void updatePost_replaceImage_uploadsFirst_commits_thenAsyncDeletesOld() {
        User alice = user("alice");
        Post post = postWithImages(alice, "i1");
        when(postRepository.findActiveById("p1")).thenReturn(Optional.of(post));
        when(postRepository.save(any(Post.class))).thenAnswer(inv -> inv.getArgument(0));
        stubUpload("http://new/n1", "new-pid-1");
        MultipartFile newFile = file("n1.jpg");

        PostResponse response = service.updatePost("alice", "p1", "new content", Set.of(), List.of(newFile));

        assertThat(response.getImages()).hasSize(1);
        assertThat(response.getImages().get(0).getImageUrl()).isEqualTo("http://new/n1");
        InOrder order = inOrder(imageService, ptm, imageCleanupService);
        order.verify(imageService).uploadImage(newFile);
        order.verify(ptm).commit(any());
        order.verify(imageCleanupService).deleteAsync(argThat(c -> sameIds(c, "pid-i1")));
        verify(imageService, never()).deleteImage(anyString());
    }

    @Test
    void updatePost_noHttpCallWhileWriteTransactionIsOpen() {
        User alice = user("alice");
        when(postRepository.findActiveById("p1")).thenReturn(Optional.of(postWithImages(alice, "i1")));
        when(postRepository.save(any(Post.class))).thenAnswer(inv -> inv.getArgument(0));
        stubUpload("http://new/n1", "new-pid-1");

        service.updatePost("alice", "p1", "c", Set.of("i1"), List.of(file("n1.jpg")));

        InOrder order = inOrder(imageService, ptm);
        order.verify(imageService).uploadImage(any());
        // the only transaction opened after the upload is the write one
        order.verify(ptm).getTransaction(argThat(def -> !def.isReadOnly()));
        ArgumentCaptor<TransactionDefinition> defs = ArgumentCaptor.forClass(TransactionDefinition.class);
        verify(ptm, times(2)).getTransaction(defs.capture());
        assertThat(defs.getAllValues().get(0).isReadOnly()).as("first tx is the read-only validation tx").isTrue();
        assertThat(defs.getAllValues().get(1).isReadOnly()).isFalse();
    }

    @Test
    void updatePost_uploadFails_keepsOldImage_noWriteTransaction() {
        User alice = user("alice");
        when(postRepository.findActiveById("p1")).thenReturn(Optional.of(postWithImages(alice, "i1")));
        when(imageService.uploadImage(any())).thenThrow(new RuntimeException("cloudinary down"));

        assertThatThrownBy(() -> service.updatePost("alice", "p1", "c", Set.of(), List.of(file("n1.jpg"))))
                .isInstanceOf(RuntimeException.class).hasMessageContaining("cloudinary down");

        verify(imageService, never()).deleteImage(anyString());
        verify(imageCleanupService, never()).deleteAsync(any());
        verify(postRepository, never()).save(any());
        verify(ptm, times(1)).getTransaction(any());   // only the read-only validation tx
    }

    @Test
    void updatePost_secondUploadFails_cleansUpFirstUploadOnly() {
        User alice = user("alice");
        when(postRepository.findActiveById("p1")).thenReturn(Optional.of(postWithImages(alice, "i1")));
        when(imageService.uploadImage(any()))
                .thenReturn(Map.of("url", "http://new/n1", "public_id", "new-pid-1"))
                .thenThrow(new RuntimeException("boom"));

        assertThatThrownBy(() -> service.updatePost("alice", "p1", "c", Set.of("i1"), List.of(file("a.jpg"), file("b.jpg"))))
                .isInstanceOf(RuntimeException.class);

        verify(imageCleanupService).deleteAsync(argThat(c -> sameIds(c, "new-pid-1")));
        verify(imageService, never()).deleteImage(anyString());
    }

    @Test
    void updatePost_commitFails_deletesNewUploadNotOldImage() {
        User alice = user("alice");
        when(postRepository.findActiveById("p1")).thenReturn(Optional.of(postWithImages(alice, "i1")));
        when(postRepository.save(any(Post.class))).thenAnswer(inv -> inv.getArgument(0));
        stubUpload("http://new/n1", "new-pid-1");
        commitOkThenFail();   // 1st commit = read-only tx, 2nd = write tx

        assertThatThrownBy(() -> service.updatePost("alice", "p1", "c", Set.of(), List.of(file("n1.jpg"))))
                .isInstanceOf(TransactionSystemException.class);

        verify(imageCleanupService).deleteAsync(argThat(c -> sameIds(c, "new-pid-1")));
        verify(imageCleanupService, never()).deleteAsync(argThat(c -> c.contains("pid-i1")));
        verify(imageService, never()).deleteImage(anyString());
    }

    @Test
    void updatePost_removingImageOnly_deletesRemovedAfterCommit_noUpload() {
        User alice = user("alice");
        when(postRepository.findActiveById("p1")).thenReturn(Optional.of(postWithImages(alice, "i1", "i2")));
        when(postRepository.save(any(Post.class))).thenAnswer(inv -> inv.getArgument(0));

        PostResponse r = service.updatePost("alice", "p1", "c", Set.of("i1"), null);

        assertThat(r.getImages()).hasSize(1);
        verify(imageService, never()).uploadImage(any());
        InOrder order = inOrder(ptm, imageCleanupService);
        order.verify(ptm, times(2)).commit(any());
        order.verify(imageCleanupService).deleteAsync(argThat(c -> sameIds(c, "pid-i2")));
    }

    @Test
    void updatePost_moreThanTenImages_400_noCloudinary() {
        User alice = user("alice");
        when(postRepository.findActiveById("p1")).thenReturn(Optional.of(postWithImages(alice, "i1")));
        List<MultipartFile> files = new ArrayList<>();
        for (int i = 0; i < 10; i++) files.add(file("f" + i + ".jpg"));

        assertThatThrownBy(() -> service.updatePost("alice", "p1", "c", Set.of("i1"), files))
                .isInstanceOf(IllegalArgumentException.class);

        verifyNoInteractions(imageService, imageCleanupService);
    }

    @Test
    void updatePost_zeroImages_400_noCloudinary() {
        User alice = user("alice");
        when(postRepository.findActiveById("p1")).thenReturn(Optional.of(postWithImages(alice, "i1")));

        assertThatThrownBy(() -> service.updatePost("alice", "p1", "c", Set.of(), List.of(emptyFile())))
                .isInstanceOf(IllegalArgumentException.class);

        verifyNoInteractions(imageService, imageCleanupService);
    }

    @Test
    void updatePost_retainedIdNotOwnedByPost_400_noCloudinary() {
        User alice = user("alice");
        when(postRepository.findActiveById("p1")).thenReturn(Optional.of(postWithImages(alice, "i1")));

        assertThatThrownBy(() -> service.updatePost("alice", "p1", "c", new HashSet<>(Set.of("i1", "foreign")), List.of(file("n.jpg"))))
                .isInstanceOf(IllegalArgumentException.class);

        verifyNoInteractions(imageService, imageCleanupService);
    }

    @Test
    void updatePost_otherUsersPost_forbidden_noCloudinary() {
        when(postRepository.findActiveById("p1")).thenReturn(Optional.of(postWithImages(user("alice"), "i1")));

        assertThatThrownBy(() -> service.updatePost("mallory", "p1", "c", Set.of(), List.of(file("n.jpg"))))
                .isInstanceOf(ForbiddenException.class);

        verifyNoInteractions(imageService, imageCleanupService);
    }

    @Test
    void updatePost_missingPost_notFound() {
        when(postRepository.findActiveById("nope")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.updatePost("alice", "nope", "c", Set.of(), List.of(file("n.jpg"))))
                .isInstanceOf(NotFoundException.class);

        verifyNoInteractions(imageService, imageCleanupService);
    }

    // ---------------------------------------------------------------- createPost

    @Test
    void createPost_uploadsBeforeTransaction_publishesEventInsideTx() {
        when(userRepository.findByUsername("alice")).thenReturn(Optional.of(user("alice")));
        stubUpload("http://new/n1", "new-pid-1");
        when(postRepository.save(any(Post.class))).thenAnswer(inv -> {
            Post p = inv.getArgument(0);
            p.setId("p-new");
            return p;
        });

        PostResponse r = service.createPost("alice", "hello", List.of(file("a.jpg")));

        assertThat(r.getId()).isEqualTo("p-new");
        InOrder order = inOrder(imageService, ptm, eventPublisher);
        order.verify(imageService).uploadImage(any());
        order.verify(ptm).getTransaction(any());
        order.verify(eventPublisher).publishEvent(any(PostCreatedEvent.class));
        order.verify(ptm).commit(any());
        verify(imageCleanupService, never()).deleteAsync(any());
    }

    @Test
    void createPost_saveFails_deletesUploadedImages() {
        when(userRepository.findByUsername("alice")).thenReturn(Optional.of(user("alice")));
        when(imageService.uploadImage(any()))
                .thenReturn(Map.of("url", "u1", "public_id", "pid-1"))
                .thenReturn(Map.of("url", "u2", "public_id", "pid-2"));
        when(postRepository.save(any(Post.class))).thenThrow(new RuntimeException("db down"));

        assertThatThrownBy(() -> service.createPost("alice", "hello", List.of(file("a.jpg"), file("b.jpg"))))
                .isInstanceOf(RuntimeException.class).hasMessageContaining("db down");

        verify(imageCleanupService).deleteAsync(argThat(c -> sameIds(c, "pid-1", "pid-2")));
        verify(eventPublisher, never()).publishEvent(any(Object.class));
    }

    @Test
    void createPost_commitFails_deletesUploadedImages() {
        when(userRepository.findByUsername("alice")).thenReturn(Optional.of(user("alice")));
        stubUpload("u1", "pid-1");
        when(postRepository.save(any(Post.class))).thenAnswer(inv -> inv.getArgument(0));
        doThrow(new TransactionSystemException("commit failed")).when(ptm).commit(any());

        assertThatThrownBy(() -> service.createPost("alice", "hello", List.of(file("a.jpg"))))
                .isInstanceOf(TransactionSystemException.class);

        verify(imageCleanupService).deleteAsync(argThat(c -> sameIds(c, "pid-1")));
    }

    @Test
    void createPost_secondUploadFails_deletesFirstUpload() {
        when(userRepository.findByUsername("alice")).thenReturn(Optional.of(user("alice")));
        when(imageService.uploadImage(any()))
                .thenReturn(Map.of("url", "u1", "public_id", "pid-1"))
                .thenThrow(new RuntimeException("boom"));

        assertThatThrownBy(() -> service.createPost("alice", "hello", List.of(file("a.jpg"), file("b.jpg"))))
                .isInstanceOf(RuntimeException.class);

        verify(imageCleanupService).deleteAsync(argThat(c -> sameIds(c, "pid-1")));
        verify(ptm, never()).getTransaction(any());
        verify(postRepository, never()).save(any());
    }

    @Test
    void createPost_noImages_400_noUpload() {
        when(userRepository.findByUsername("alice")).thenReturn(Optional.of(user("alice")));

        assertThatThrownBy(() -> service.createPost("alice", "hi", List.of()))
                .isInstanceOf(IllegalArgumentException.class);

        verifyNoInteractions(imageService, imageCleanupService);
    }

    // ---------------------------------------------------------------- deletePost

    @Test
    void deletePost_deletesImagesOnlyAfterCommit() {
        User alice = user("alice");
        when(postRepository.findActiveById("p1")).thenReturn(Optional.of(postWithImages(alice, "i1", "i2")));

        service.deletePost("alice", "p1");

        InOrder order = inOrder(postRepository, ptm, imageCleanupService);
        order.verify(postRepository).delete(any(Post.class));
        order.verify(ptm).commit(any());
        order.verify(imageCleanupService).deleteAsync(argThat(c -> sameIds(c, "pid-i1", "pid-i2")));
        verify(imageService, never()).deleteImage(anyString());
    }

    @Test
    void deletePost_commitFails_imagesKept() {
        User alice = user("alice");
        when(postRepository.findActiveById("p1")).thenReturn(Optional.of(postWithImages(alice, "i1")));
        doThrow(new TransactionSystemException("commit failed")).when(ptm).commit(any());

        assertThatThrownBy(() -> service.deletePost("alice", "p1")).isInstanceOf(TransactionSystemException.class);

        verify(imageCleanupService, never()).deleteAsync(any());
        verify(imageService, never()).deleteImage(anyString());
    }

    @Test
    void deletePost_otherUser_forbidden() {
        when(postRepository.findActiveById("p1")).thenReturn(Optional.of(postWithImages(user("alice"), "i1")));

        assertThatThrownBy(() -> service.deletePost("mallory", "p1")).isInstanceOf(ForbiddenException.class);

        verify(postRepository, never()).delete(any(Post.class));
        verifyNoInteractions(imageService, imageCleanupService);
    }

    @Test
    void deletePost_missing_notFound() {
        when(postRepository.findActiveById("nope")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.deletePost("alice", "nope")).isInstanceOf(NotFoundException.class);

        verifyNoInteractions(imageService, imageCleanupService);
    }
}
