package com.social.feed.controller;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.client.RestTemplate;

import java.util.*;

@RestController
@RequestMapping("/feed")
public class FeedController {

  private final StringRedisTemplate redis;
  private final RestTemplate rest;
  private final String feedIngestorUrl;

  public FeedController(StringRedisTemplate redis, RestTemplate rest,
                        @Value("${services.feed-ingestor.url:http://localhost:8090}") String feedIngestorUrl) {
    this.redis = redis;
    this.rest = rest;
    this.feedIngestorUrl = feedIngestorUrl;
  }

  @GetMapping
  public ResponseEntity<List<Map<String, Object>>> getFeed(
      @RequestParam String userId,
      @RequestParam(defaultValue = "1") int page,
      @RequestParam(defaultValue = "10") int limit
  ) {
    String key = "feed:" + userId;
    int start = Math.max(0, (page - 1) * limit);
    int end = start + limit - 1;

    Set<String> ids = redis.opsForZSet().reverseRange(key, start, end);
    if (ids == null || ids.isEmpty()) {
      return ResponseEntity.ok(Collections.emptyList());
    }

    // One batched call instead of one HTTP round-trip (and one SQL query) per post.
    Map<String, Map<String, Object>> byId = new HashMap<>();
    try {
      Map<?, ?>[] posts = rest.getForObject(
          feedIngestorUrl + "/post/batch?ids=" + String.join(",", ids), Map[].class);
      if (posts != null) {
        for (Map<?, ?> p : posts) {
          @SuppressWarnings("unchecked")
          Map<String, Object> asMap = new LinkedHashMap<>((Map<String, Object>) p);
          byId.put(String.valueOf(asMap.get("id")), asMap);
        }
      }
    } catch (Exception ex) {
      // degrade gracefully: return ids only
    }

    // Keep the ranked order from the Redis ZSET.
    List<Map<String, Object>> out = new ArrayList<>(ids.size());
    for (String id : ids) {
      Map<String, Object> post = byId.get(id);
      out.add(post != null ? post : Map.of("postId", id));
    }
    return ResponseEntity.ok(out);
  }
}
