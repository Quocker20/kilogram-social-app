package com.kilogram.backendcore.repository;

import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Slice;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

import java.lang.reflect.Method;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Guards the signatures/annotations of the repository methods that later work packages build on.
 * Real query execution is covered by the IT_MYSQL-gated integration tests.
 */
class RepositoryContractTest {

    private static Method m(Class<?> repo, String name, Class<?>... params) throws Exception {
        return repo.getMethod(name, params);
    }

    @Test
    void likeRepositoryInsertIgnoreAndDelete() throws Exception {
        Method insert = m(LikeRepository.class, "insertIgnore", String.class, String.class);
        assertEquals(int.class, insert.getReturnType());
        assertNotNull(insert.getAnnotation(Modifying.class));
        Query q = insert.getAnnotation(Query.class);
        assertTrue(q.nativeQuery());
        assertTrue(q.value().toUpperCase().startsWith("INSERT IGNORE INTO LIKES"));

        Method del = m(LikeRepository.class, "deleteLike", String.class, String.class);
        assertEquals(int.class, del.getReturnType());
        assertNotNull(del.getAnnotation(Modifying.class));
        assertTrue(del.getAnnotation(Query.class).value().toUpperCase().contains("DELETE FROM LIKE"));
    }

    @Test
    void followRepositoryAtomicOps() throws Exception {
        Method insert = m(FollowRepository.class, "insertIgnore", String.class, String.class);
        assertEquals(int.class, insert.getReturnType());
        assertNotNull(insert.getAnnotation(Modifying.class));
        Query q = insert.getAnnotation(Query.class);
        assertTrue(q.nativeQuery());
        assertTrue(q.value().toUpperCase().startsWith("INSERT IGNORE INTO FOLLOWS"));

        Method del = m(FollowRepository.class, "deleteFollow", String.class, String.class);
        assertEquals(int.class, del.getReturnType());
        assertNotNull(del.getAnnotation(Modifying.class));

        assertEquals(boolean.class,
                m(FollowRepository.class, "existsByFollowerIdAndFollowingId", String.class, String.class).getReturnType());

        Method keyset = m(FollowRepository.class, "findActiveFollowerIdsByFollowingId",
                String.class, String.class, Pageable.class);
        assertEquals(Slice.class, keyset.getReturnType());
        String jpql = keyset.getAnnotation(Query.class).value();
        assertTrue(jpql.contains("f.follower.id > :afterId"), jpql);
        assertTrue(jpql.contains("ORDER BY f.follower.id"), jpql);
    }

    @Test
    void postRepositoryActiveLookups() throws Exception {
        assertEquals(boolean.class, m(PostRepository.class, "existsActiveById", String.class).getReturnType());
        assertEquals(Optional.class, m(PostRepository.class, "findActiveById", String.class).getReturnType());
        Method popular = m(PostRepository.class, "findRecentPopular", LocalDateTime.class, Pageable.class);
        assertEquals(List.class, popular.getReturnType());
        String jpql = popular.getAnnotation(Query.class).value();
        assertTrue(jpql.contains("isActive = true"), jpql);
        assertTrue(jpql.contains("likeCount DESC"), jpql);
    }

    @Test
    void lockingQueriesAreNativeForUpdateAndDeterministicallyOrdered() throws Exception {
        Method lockPost = m(PostRepository.class, "lockActiveById", String.class);
        assertEquals(Optional.class, lockPost.getReturnType());
        Query pq = lockPost.getAnnotation(Query.class);
        assertTrue(pq.nativeQuery());
        String psql = pq.value().toUpperCase();
        assertTrue(psql.endsWith("FOR UPDATE"), pq.value());
        // TiDB cannot resolve a table alias in FOR UPDATE OF, so the query must not use it.
        assertFalse(psql.contains("FOR UPDATE OF"), pq.value());
        assertTrue(psql.contains("IS_ACTIVE = 1"), pq.value());

        Method lockPair = m(UserRepository.class, "lockPair", String.class, String.class);
        assertEquals(List.class, lockPair.getReturnType());
        Query uq = lockPair.getAnnotation(Query.class);
        assertTrue(uq.nativeQuery());
        String usql = uq.value().toUpperCase();
        assertTrue(usql.contains("ORDER BY ID FOR UPDATE"), uq.value());
    }

    @Test
    void userRepositorySearchAndTokenVersion() throws Exception {
        Method search = m(UserRepository.class, "searchActiveUsersByKeyword", String.class, Pageable.class);
        assertEquals(List.class, search.getReturnType());
        // legacy single-arg variant must remain so other packages compile independently
        assertNotNull(m(UserRepository.class, "searchActiveUsersByKeyword", String.class));

        Method inc = m(UserRepository.class, "incrementTokenVersion", String.class);
        assertEquals(int.class, inc.getReturnType());
        assertNotNull(inc.getAnnotation(Modifying.class));
        assertTrue(inc.getAnnotation(Query.class).value().contains("tokenVersion = u.tokenVersion + 1"));

        Method read = m(UserRepository.class, "findTokenVersionById", String.class);
        assertEquals(int.class, read.getReturnType());
        assertTrue(read.getAnnotation(Query.class).value().contains("SELECT u.tokenVersion"));
    }

    @Test
    void postImageRepositoryBatchedThumbnails() throws Exception {
        Method t = m(PostImageRepository.class, "findThumbnailsByPostIds", java.util.Collection.class);
        assertEquals(List.class, t.getReturnType());
        String jpql = t.getAnnotation(Query.class).value();
        assertTrue(jpql.contains("pi.post.id IN :postIds"), jpql);
        assertTrue(jpql.contains("MIN(p2.displayOrder)"), jpql);
    }

    @Test
    void legacyMethodsAreKept() throws Exception {
        assertNotNull(m(LikeRepository.class, "deleteByPostIdAndUserId", String.class, String.class));
        assertNotNull(m(LikeRepository.class, "existsByPostIdAndUserId", String.class, String.class));
        assertNotNull(m(FollowRepository.class, "findFollowerUsernamesByFollowingUsername", String.class));
    }
}
