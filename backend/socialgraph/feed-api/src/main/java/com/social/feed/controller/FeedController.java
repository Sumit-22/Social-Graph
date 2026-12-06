package com.social.feed.controller;

import com.social.feed.service.FeedService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.client.RestTemplate;

import java.util.*;

@RestController
@RequestMapping("/feed")
public class FeedController {

  private final FeedService feedService;
  private final RestTemplate rest;
  private final String feedIngestorUrl;

  public FeedController(FeedService feedService, RestTemplate rest,
                        @Value("${services.feed-ingestor.url:http://localhost:8090}") String feedIngestorUrl) {
    this.feedService = feedService;
    this.rest = rest;
    this.feedIngestorUrl = feedIngestorUrl;
  }

  @GetMapping
  public ResponseEntity<List<Map<String, Object>>> getFeed(
      @RequestParam String userId,
      @RequestParam(defaultValue = "1") int page,
      @RequestParam(defaultValue = "10") int limit
  ) {
    int start = Math.max(0, (page - 1) * limit);

    List<String> ids = feedService.rankedPostIds(userId, start, limit);
    if (ids.isEmpty()) {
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

    // Keep the ranked order from FeedService.
    List<Map<String, Object>> out = new ArrayList<>(ids.size());
    for (String id : ids) {
      Map<String, Object> post = byId.get(id);
      out.add(post != null ? post : Map.of("postId", id));
    }
    return ResponseEntity.ok(out);
  }
}
