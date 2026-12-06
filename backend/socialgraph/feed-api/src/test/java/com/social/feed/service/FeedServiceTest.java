package com.social.feed.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.DefaultTypedTuple;
import org.springframework.data.redis.core.SetOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ZSetOperations;
import org.springframework.data.redis.core.ZSetOperations.TypedTuple;
import org.springframework.web.client.RestTemplate;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Plain unit test with mocked Redis and RestTemplate; no Spring context. */
class FeedServiceTest {

    private StringRedisTemplate redis;
    private ZSetOperations<String, String> zset;
    private SetOperations<String, String> sets;
    private RestTemplate rest;
    private FeedService service;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        redis = mock(StringRedisTemplate.class);
        zset = mock(ZSetOperations.class);
        sets = mock(SetOperations.class);
        rest = mock(RestTemplate.class);
        when(redis.opsForZSet()).thenReturn(zset);
        when(redis.opsForSet()).thenReturn(sets);
        service = new FeedService(redis, rest, "http://users", 60);
    }

    private static Set<TypedTuple<String>> tuples(Object... idScorePairs) {
        Set<TypedTuple<String>> out = new LinkedHashSet<>();
        for (int i = 0; i < idScorePairs.length; i += 2) {
            out.add(new DefaultTypedTuple<>((String) idScorePairs[i], (Double) idScorePairs[i + 1]));
        }
        return out;
    }

    @Test
    void mergeSortsByScoreAndPaginates() {
        var pushed = tuples("p1", 10.0, "p2", 7.0);
        var pulled = tuples("c1", 9.0, "c2", 8.0);
        assertEquals(List.of("p1", "c1", "c2", "p2"), FeedService.merge(List.of(pushed, pulled), 0, 10));
        assertEquals(List.of("c2", "p2"), FeedService.merge(List.of(pushed, pulled), 2, 2));
    }

    @Test
    void mergeKeepsHighestScoreForDuplicateIds() {
        var a = tuples("x", 5.0, "y", 4.0);
        var b = tuples("x", 3.0);
        assertEquals(List.of("x", "y"), FeedService.merge(List.of(a, b), 0, 10));
    }

    @Test
    void noBigAuthorsUsesSingleRangeRead() {
        when(sets.members("celebrities")).thenReturn(Set.of());
        when(zset.reverseRange("feed:bob", 0, 9)).thenReturn(new LinkedHashSet<>(List.of("p2", "p1")));

        assertEquals(List.of("p2", "p1"), service.rankedPostIds("bob", 0, 10));
        verifyNoInteractions(rest);
    }

    @Test
    void readerWhoFollowsBigAuthorGetsTheirPostsMergedIn() {
        when(sets.members("celebrities")).thenReturn(Set.of("star", "otherStar"));
        when(sets.members("following:bob")).thenReturn(Set.of("star", "alice", ""));
        when(zset.reverseRangeWithScores("feed:bob", 0, 9)).thenReturn(tuples("a1", 100.0));
        when(zset.reverseRangeWithScores("posts:star", 0, 9)).thenReturn(tuples("s1", 101.0, "s0", 50.0));

        assertEquals(List.of("s1", "a1", "s0"), service.rankedPostIds("bob", 0, 10));
        verify(zset, never()).reverseRangeWithScores(eq("posts:otherStar"), anyLong(), anyLong());
    }

    @Test
    void followingListIsFetchedOnceAndCached() {
        when(sets.members("celebrities")).thenReturn(Set.of("star"));
        when(sets.members("following:bob")).thenReturn(Set.of());
        when(rest.getForObject("http://users/users/bob/following", String[].class))
                .thenReturn(new String[]{"star"});
        when(zset.reverseRangeWithScores(anyString(), anyLong(), anyLong())).thenReturn(Set.of());

        service.rankedPostIds("bob", 0, 10);

        verify(sets).add(eq("following:bob"), any(String[].class));
        verify(redis).expire(eq("following:bob"), any(java.time.Duration.class));
    }

    @Test
    void userServiceDownFallsBackToPushFeed() {
        when(sets.members("celebrities")).thenReturn(Set.of("star"));
        when(sets.members("following:bob")).thenReturn(Set.of());
        when(rest.getForObject(anyString(), eq(String[].class))).thenThrow(new RuntimeException("down"));
        when(zset.reverseRange("feed:bob", 0, 9)).thenReturn(new LinkedHashSet<>(List.of("p1")));

        assertEquals(List.of("p1"), service.rankedPostIds("bob", 0, 10));
    }
}
