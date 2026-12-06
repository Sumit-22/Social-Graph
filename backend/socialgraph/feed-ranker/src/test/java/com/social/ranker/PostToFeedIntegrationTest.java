package com.social.ranker;

import com.social.ranker.model.FollowerAffinity;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.client.RestTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;

import java.time.Duration;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Post event → feed, with a real Kafka broker and a real Redis (Testcontainers).
 * user-service is replaced by a mocked RestTemplate. Skipped when Docker is not available.
 */
@SpringBootTest(properties = {
        "fanout.celebrity-threshold=2",
        "management.tracing.enabled=false"
})
@Testcontainers(disabledWithoutDocker = true)
class PostToFeedIntegrationTest {

    private static final String USERS = "http://localhost:8080/users/";
    private static final double HOUR_MS = 3_600_000.0;

    @Container
    static final KafkaContainer KAFKA = new KafkaContainer("apache/kafka-native:3.8.0");

    @Container
    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7").withExposedPorts(6379);

    @DynamicPropertySource
    static void containerProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.kafka.bootstrap-servers", KAFKA::getBootstrapServers);
        registry.add("spring.data.redis.host", REDIS::getHost);
        registry.add("spring.data.redis.port", () -> REDIS.getMappedPort(6379));
    }

    @MockBean
    private RestTemplate userService;

    @Autowired
    private StringRedisTemplate redis;

    private void publish(long postId, String author, long timestamp) throws Exception {
        String json = String.format(
                "{\"postId\":%d,\"authorId\":\"%s\",\"content\":\"hello\",\"timestamp\":%d}",
                postId, author, timestamp);
        Map<String, Object> config = Map.of(
                ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers(),
                ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class,
                ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class);
        try (KafkaProducer<String, String> producer = new KafkaProducer<>(config)) {
            producer.send(new ProducerRecord<>("post-created", author, json)).get();
        }
    }

    @Test
    void postFromNormalAuthorIsPushedToEveryFollowerWithTheirOwnScore() throws Exception {
        when(userService.getForObject(USERS + "alice/followers/count", Long.class)).thenReturn(2L);
        when(userService.getForObject(USERS + "alice/followers/affinity", FollowerAffinity[].class))
                .thenReturn(new FollowerAffinity[]{
                        new FollowerAffinity("bob", true, 10),    // affinity 1.0
                        new FollowerAffinity("carol", false, 0)   // affinity 0.0
                });
        long ts = System.currentTimeMillis();

        publish(1001, "alice", ts);

        await().atMost(Duration.ofSeconds(60)).untilAsserted(() -> {
            assertThat(redis.opsForZSet().score("feed:bob", "1001")).isNotNull();
            assertThat(redis.opsForZSet().score("feed:carol", "1001")).isNotNull();
        });
        assertThat(redis.opsForZSet().score("feed:bob", "1001")).isCloseTo(ts / HOUR_MS + 12, within(1e-6));
        assertThat(redis.opsForZSet().score("feed:carol", "1001")).isCloseTo(ts / HOUR_MS, within(1e-6));
        assertThat(redis.opsForSet().isMember("celebrities", "alice")).isFalse();
    }

    @Test
    void postFromBigAuthorIsStoredOnceForPullInsteadOfFannedOut() throws Exception {
        when(userService.getForObject(USERS + "star/followers/count", Long.class)).thenReturn(5L);
        long ts = System.currentTimeMillis();

        publish(2001, "star", ts);

        await().atMost(Duration.ofSeconds(60)).untilAsserted(() ->
                assertThat(redis.opsForZSet().score("posts:star", "2001")).isNotNull());
        assertThat(redis.opsForZSet().score("posts:star", "2001")).isCloseTo(ts / HOUR_MS, within(1e-6));
        assertThat(redis.opsForSet().isMember("celebrities", "star")).isTrue();
        // The follower list is never fetched, so there is no per-follower write.
        verify(userService, never()).getForObject(contains("star/followers/affinity"), eq(FollowerAffinity[].class));
    }
}
