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
    private final StringRedisTemplate redis;
    private final RestTemplate rest;
    private final String userServiceUrl;
    private final FeedScorer scorer;

    @Autowired
    @Lazy
    private FeedRankerConsumer self;

    public FeedRankerConsumer(StringRedisTemplate redis, RestTemplate rest,
                              @Value("${services.user-service.url:http://localhost:8080}") String userServiceUrl,
                              FeedScorer scorer) {
        this.redis = redis;
        this.rest = rest;
        this.userServiceUrl = userServiceUrl;
        this.scorer = scorer;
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
        List<FollowerAffinity> followers = fetchFollowers(evt.getAuthorId());

        if (followers.isEmpty()) {
            logger.warn("No followers found for author: {}", evt.getAuthorId());
            return;
        }

        String postId = String.valueOf(evt.getPostId());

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
                        ops.opsForZSet().removeRange(key, 0, -101);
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