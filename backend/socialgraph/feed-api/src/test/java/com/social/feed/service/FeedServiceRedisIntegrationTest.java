package com.social.feed.service;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.web.client.RestTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

/**
 * Read side of the feed against a real Redis (Testcontainers): the keys are written the way
 * feed-ranker writes them, and FeedService must return the merged, ranked page.
 * Skipped when Docker is not available.
 */
@Testcontainers(disabledWithoutDocker = true)
class FeedServiceRedisIntegrationTest {

    @Container
    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7").withExposedPorts(6379);

    private static LettuceConnectionFactory connectionFactory;
    private static StringRedisTemplate redis;

    private RestTemplate userService;
    private FeedService feedService;

    @BeforeAll
    static void connect() {
        connectionFactory = new LettuceConnectionFactory(
                new RedisStandaloneConfiguration(REDIS.getHost(), REDIS.getMappedPort(6379)));
        connectionFactory.afterPropertiesSet();
        connectionFactory.start();
        redis = new StringRedisTemplate(connectionFactory);
    }

    @AfterAll
    static void disconnect() {
        connectionFactory.destroy();
    }

    @BeforeEach
    void setUp() {
        redis.getConnectionFactory().getConnection().serverCommands().flushAll();
        userService = mock(RestTemplate.class);
        feedService = new FeedService(redis, userService, "http://users", 60);
    }

    @Test
    void pushedFeedIsReturnedInScoreOrderWithPagination() {
        redis.opsForZSet().add("feed:bob", "1", 100.0);
        redis.opsForZSet().add("feed:bob", "2", 102.0);
        redis.opsForZSet().add("feed:bob", "3", 101.0);

        assertThat(feedService.rankedPostIds("bob", 0, 10)).containsExactly("2", "3", "1");
        assertThat(feedService.rankedPostIds("bob", 1, 1)).containsExactly("3");
        verifyNoInteractions(userService);
    }

    @Test
    void postsFromFollowedBigAuthorAreMergedIntoThePushedFeed() {
        redis.opsForZSet().add("feed:bob", "1", 100.0);
        redis.opsForZSet().add("feed:bob", "2", 102.0);
        redis.opsForZSet().add("posts:star", "9", 101.0);
        redis.opsForZSet().add("posts:other", "8", 200.0);   // big author bob does not follow
        redis.opsForSet().add("celebrities", "star", "other");
        when(userService.getForObject("http://users/users/bob/following", String[].class))
                .thenReturn(new String[]{"star", "alice"});

        assertThat(feedService.rankedPostIds("bob", 0, 10)).containsExactly("2", "9", "1");

        // Following list is now cached in Redis with a TTL; the second read does not call user-service.
        assertThat(redis.getExpire("following:bob")).isPositive();
        assertThat(feedService.rankedPostIds("bob", 0, 10)).isEqualTo(List.of("2", "9", "1"));
        verify(userService, times(1)).getForObject("http://users/users/bob/following", String[].class);
    }
}
