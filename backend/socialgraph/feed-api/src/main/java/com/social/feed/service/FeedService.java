package com.social.feed.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ZSetOperations.TypedTuple;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;

import java.time.Duration;
import java.util.*;

/**
 * Builds the ranked list of post ids for one reader (hybrid fan-out, read side).
 *
 * <ul>
 *   <li>Push: feed-ranker already wrote posts from normal authors into {@code feed:{reader}}.</li>
 *   <li>Pull: big authors (in the {@code celebrities} set) are not fanned out; their posts sit in
 *       {@code posts:{author}} and are merged in here for readers who follow them.</li>
 * </ul>
 * If no big author exists, or the reader follows none, this is a single ZREVRANGE as before.
 */
@Service
public class FeedService {

    private static final Logger logger = LoggerFactory.getLogger(FeedService.class);

    // Redis keys shared with feed-ranker.
    static final String CELEBRITIES_KEY = "celebrities";
    static final String AUTHOR_POSTS_PREFIX = "posts:";
    static final String FOLLOWING_CACHE_PREFIX = "following:";
    /** Stored in the cached following set so "follows nobody" is cached too (usernames are never empty). */
    static final String EMPTY_MARKER = "";

    private final StringRedisTemplate redis;
    private final RestTemplate rest;
    private final String userServiceUrl;
    private final Duration followingCacheTtl;

    public FeedService(StringRedisTemplate redis, RestTemplate rest,
                       @Value("${services.user-service.url:http://localhost:8080}") String userServiceUrl,
                       @Value("${feed.following-cache-seconds:60}") long followingCacheSeconds) {
        this.redis = redis;
        this.rest = rest;
        this.userServiceUrl = userServiceUrl;
        this.followingCacheTtl = Duration.ofSeconds(followingCacheSeconds);
    }

    /** Post ids for one page of the reader's feed, highest score first. */
    public List<String> rankedPostIds(String userId, int start, int limit) {
        int end = start + limit - 1;
        String feedKey = "feed:" + userId;

        List<String> bigAuthors = followedBigAuthors(userId);
        if (bigAuthors.isEmpty()) {
            Set<String> ids = redis.opsForZSet().reverseRange(feedKey, start, end);
            return ids == null ? List.of() : new ArrayList<>(ids);
        }

        // Take the top (end + 1) from every source; the merged page can only come from those.
        List<Collection<TypedTuple<String>>> sources = new ArrayList<>();
        sources.add(redis.opsForZSet().reverseRangeWithScores(feedKey, 0, end));
        for (String author : bigAuthors) {
            sources.add(redis.opsForZSet().reverseRangeWithScores(AUTHOR_POSTS_PREFIX + author, 0, end));
        }
        return merge(sources, start, limit);
    }

    /** Merges scored ids from several sorted sources and returns one page, highest score first. */
    static List<String> merge(List<? extends Collection<TypedTuple<String>>> sources, int start, int limit) {
        Map<String, Double> best = new HashMap<>();
        for (Collection<TypedTuple<String>> source : sources) {
            if (source == null) continue;
            for (TypedTuple<String> t : source) {
                if (t.getValue() == null || t.getScore() == null) continue;
                best.merge(t.getValue(), t.getScore(), Math::max);
            }
        }
        return best.entrySet().stream()
                .sorted(Map.Entry.<String, Double>comparingByValue().reversed()
                        .thenComparing(Map.Entry.comparingByKey(Comparator.reverseOrder())))
                .skip(start)
                .limit(limit)
                .map(Map.Entry::getKey)
                .toList();
    }

    /** Big authors the reader follows. On any error, falls back to the push-only feed. */
    private List<String> followedBigAuthors(String userId) {
        try {
            Set<String> celebrities = redis.opsForSet().members(CELEBRITIES_KEY);
            if (celebrities == null || celebrities.isEmpty()) {
                return List.of();
            }
            Set<String> following = following(userId);
            List<String> result = new ArrayList<>();
            for (String c : celebrities) {
                if (following.contains(c)) result.add(c);
            }
            return result;
        } catch (Exception e) {
            logger.warn("Could not load followed big authors for {}; serving push feed only", userId, e);
            return List.of();
        }
    }

    /** Accounts the reader follows, cached in Redis for a short time to avoid a user-service call per read. */
    private Set<String> following(String userId) {
        String cacheKey = FOLLOWING_CACHE_PREFIX + userId;
        Set<String> cached = redis.opsForSet().members(cacheKey);
        if (cached != null && !cached.isEmpty()) {
            return cached;
        }
        String[] fetched = rest.getForObject(userServiceUrl + "/users/" + userId + "/following", String[].class);
        Set<String> following = new HashSet<>(fetched == null ? List.of() : Arrays.asList(fetched));

        String[] toCache = new String[following.size() + 1];
        following.toArray(toCache);
        toCache[toCache.length - 1] = EMPTY_MARKER;
        redis.opsForSet().add(cacheKey, toCache);
        redis.expire(cacheKey, followingCacheTtl);
        return following;
    }
}
