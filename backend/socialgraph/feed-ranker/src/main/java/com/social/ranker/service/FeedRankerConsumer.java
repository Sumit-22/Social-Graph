package com.social.ranker.service;

import com.social.ranker.kafka.PostEvent;
import com.social.ranker.model.FollowerAffinity;
import io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker;
import io.github.resilience4j.retry.annotation.Retry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Lazy;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.annotation.RetryableTopic;
import org.springframework.kafka.retrytopic.DltStrategy;
import org.springframework.kafka.support.KafkaHeaders;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.client.RestClientException;
import org.springframework.retry.annotation.Backoff;

import java.util.Arrays;
import java.util.List;

@Service
public class FeedRankerConsumer {

    private static final Logger logger = LoggerFactory.getLogger(FeedRankerConsumer.class);

    // Redis keys shared with feed-api (pull side of the hybrid fan-out).
    static final String CELEBRITIES_KEY = "celebrities";
    static final String AUTHOR_POSTS_PREFIX = "posts:";
    private static final int MAX_ENTRIES = 100;

    private final StringRedisTemplate redis;
    private final RestTemplate rest;
    private final String userServiceUrl;
    private final FeedScorer scorer;
    private final long celebrityThreshold;

    @Autowired
    @Lazy
    private FeedRankerConsumer self;

    public FeedRankerConsumer(StringRedisTemplate redis, RestTemplate rest,
                              @Value("${services.user-service.url:http://localhost:8080}") String userServiceUrl,
                              FeedScorer scorer,
                              @Value("${fanout.celebrity-threshold:10000}") long celebrityThreshold) {
        this.redis = redis;
        this.rest = rest;
        this.userServiceUrl = userServiceUrl;
        this.scorer = scorer;
        this.celebrityThreshold = celebrityThreshold;
    }

    // Up to 3 attempts (1s, then 2s backoff) via retry topics; after that the event goes to post-created-dlt.
    @RetryableTopic(
            attempts = "3",
            backoff = @Backoff(delay = 1000, multiplier = 2.0),
            dltStrategy = DltStrategy.FAIL_ON_ERROR,
            dltTopicSuffix = "-dlt"
    )
    @KafkaListener(topics = "post-created", groupId = "feed-ranker-group")
    public void onMessage(PostEvent evt, @Header(KafkaHeaders.RECEIVED_TOPIC) String topic) {
        try {
            logger.info("Processing post event: {} from topic: {}", evt.getPostId(), topic);
            self.processPostEvent(evt);
        } catch (Exception e) {
            logger.error("Error processing post event: {}", evt.getPostId(), e);
            throw new RuntimeException("Failed to process post event", e);
        }
    }

    @CircuitBreaker(name = "user-service", fallbackMethod = "fallbackGetFollowers")
    @Retry(name = "user-service")
    public void processPostEvent(PostEvent evt) {
        String postId = String.valueOf(evt.getPostId());

        // Hybrid fan-out: big authors are not pushed to every follower (O(followers) writes per post).
        // Their posts are stored once and feed-api pulls them in when a follower reads the feed.
        long followerCount = fetchFollowerCount(evt.getAuthorId());
        if (followerCount > celebrityThreshold) {
            storeForPull(evt, postId);
            logger.info("Author {} has {} followers (> {}): stored post {} for pull on read",
                    evt.getAuthorId(), followerCount, celebrityThreshold, postId);
            return;
        }

        List<FollowerAffinity> followers = fetchFollowers(evt.getAuthorId());

        if (followers.isEmpty()) {
            logger.warn("No followers found for author: {}", evt.getAuthorId());
            return;
        }

        // Each follower gets their own score (post time + affinity boost).
        // Pipeline the whole fan-out: 2 commands per follower in one network round-trip
        // instead of 2 blocking round-trips per follower.
        try {
            redis.executePipelined(new org.springframework.data.redis.core.SessionCallback<Object>() {
                @Override
                @SuppressWarnings("unchecked")
                public Object execute(org.springframework.data.redis.core.RedisOperations ops) {
                    for (FollowerAffinity f : followers) {
                        String key = "feed:" + f.username();
                        double score = scorer.score(evt.getTimestamp(), scorer.affinity(f));
                        ops.opsForZSet().add(key, postId, score);
                        ops.opsForZSet().removeRange(key, 0, -(MAX_ENTRIES + 1));
                    }
                    return null;
                }
            });
            logger.debug("Fanned out post {} to {} followers", postId, followers.size());
        } catch (Exception e) {
            logger.error("Error fanning out post {} to follower feeds", postId, e);
            throw e;
        }
    }

    /**
     * Pull side: one write to the author's own post list instead of one per follower. The score has
     * no affinity boost because it is shared by all followers. An author stays in the set once added,
     * so posts already stored for pull stay visible even if the follower count drops later.
     */
    private void storeForPull(PostEvent evt, String postId) {
        String key = AUTHOR_POSTS_PREFIX + evt.getAuthorId();
        double score = scorer.score(evt.getTimestamp(), 0.0);
        redis.executePipelined(new org.springframework.data.redis.core.SessionCallback<Object>() {
            @Override
            @SuppressWarnings("unchecked")
            public Object execute(org.springframework.data.redis.core.RedisOperations ops) {
                ops.opsForZSet().add(key, postId, score);
                ops.opsForZSet().removeRange(key, 0, -(MAX_ENTRIES + 1));
                ops.opsForSet().add(CELEBRITIES_KEY, evt.getAuthorId());
                return null;
            }
        });
    }

    private long fetchFollowerCount(String authorId) {
        Long count = rest.getForObject(userServiceUrl + "/users/" + authorId + "/followers/count", Long.class);
        return count == null ? 0 : count;
    }

    private List<FollowerAffinity> fetchFollowers(String authorId) {
        String followersUrl = userServiceUrl + "/users/" + authorId + "/followers/affinity";
        try {
            logger.info("Fetching followers for author: {}", authorId);
            FollowerAffinity[] followers = rest.getForObject(followersUrl, FollowerAffinity[].class);
            return followers == null ? List.of() : Arrays.asList(followers);
        } catch (RestClientException e) {
            logger.error("Failed to fetch followers for author: {}", authorId, e);
            throw e;
        }
    }

    public void fallbackGetFollowers(PostEvent evt, Exception e) {
        logger.warn("Circuit breaker fallback for author: {}", evt.getAuthorId());
    }
}