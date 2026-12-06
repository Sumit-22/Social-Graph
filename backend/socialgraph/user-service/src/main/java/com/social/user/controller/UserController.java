package com.social.user.controller;

import com.social.user.dto.FollowerAffinity;
import com.social.user.entity.User;
import com.social.user.repository.UserRepository;
import com.social.user.service.FollowService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/users")
public class UserController {

  private final UserRepository userRepository;
  private final FollowService followService;

  public UserController(UserRepository userRepository, FollowService followService) {
    this.userRepository = userRepository;
    this.followService = followService;
  }

  @PostMapping("/create")
  public ResponseEntity<User> create(@RequestBody User u) {
    if (u.getUsername() == null || u.getUsername().isBlank()) {
      return ResponseEntity.badRequest().build();
    }
    return ResponseEntity.ok(userRepository.save(u));
  }

  @PostMapping("/{from}/follow/{to}")
  public ResponseEntity<?> follow(@PathVariable String from, @PathVariable String to) {
    try {
      followService.follow(from, to);
      return ResponseEntity.ok(java.util.Map.of("status", "success", "message", "Successfully followed " + to));
    } catch (IllegalArgumentException e) {
      return ResponseEntity.badRequest().body(java.util.Map.of("status", "error", "message", e.getMessage()));
    } catch (Exception e) {
      return ResponseEntity.status(500).body(java.util.Map.of("status", "error", "message", "Internal server error: " + e.getMessage()));
    }
  }

  @GetMapping("/{username}/followers")
  public ResponseEntity<List<String>> followers(@PathVariable String username) {
    return ResponseEntity.ok(followService.followersOf(username));
  }

  /** Number of followers; feed-ranker uses it to pick push or pull fan-out. */
  @GetMapping("/{username}/followers/count")
  public ResponseEntity<Long> followerCount(@PathVariable String username) {
    return ResponseEntity.ok(followService.followerCount(username));
  }

  /** Followers plus affinity signals (mutual follow, shared following); used by feed-ranker. */
  @GetMapping("/{username}/followers/affinity")
  public ResponseEntity<List<FollowerAffinity>> followersWithAffinity(@PathVariable String username) {
    return ResponseEntity.ok(followService.followersWithAffinity(username));
  }

  @GetMapping("/{username}/following")
  public ResponseEntity<List<String>> following(@PathVariable String username) {
    return ResponseEntity.ok(followService.followingOf(username));
  }
}
