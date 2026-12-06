package com.social.user.service;

import com.social.user.graph.FollowNode;
import com.social.user.dto.FollowerAffinity;
import com.social.user.repository.FollowRepository;
import com.social.user.repository.FollowerAffinityRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Service
public class FollowService {
  private final FollowRepository followRepository;
  private final FollowerAffinityRepository affinityRepository;

  public FollowService(FollowRepository followRepository, FollowerAffinityRepository affinityRepository) {
    this.followRepository = followRepository;
    this.affinityRepository = affinityRepository;
  }

  /** Followers of {@code username} with the graph signals feed-ranker uses for affinity. */
  public List<FollowerAffinity> followersWithAffinity(String username) {
    if (username == null || username.isBlank()) {
      throw new IllegalArgumentException("Username cannot be null or empty");
    }
    return affinityRepository.findFollowersWithAffinity(username);
  }

  @Transactional("neo4jTransactionManager")
  public FollowNode follow(String from, String to) {
    if (from == null || from.isBlank() || to == null || to.isBlank()) {
      throw new IllegalArgumentException("Username cannot be null or empty");
    }
    if (from.equals(to)) {
      throw new IllegalArgumentException("Cannot follow yourself");
    }
    try {
      return followRepository.createFollow(from, to);
    } catch (Exception e) {
      throw new RuntimeException("Failed to create follow relationship: " + e.getMessage(), e);
    }
  }

  public List<String> followersOf(String username) {
    if (username == null || username.isBlank()) {
      throw new IllegalArgumentException("Username cannot be null or empty");
    }
    return followRepository.findFollowers(username);
  }

  public long followerCount(String username) {
    if (username == null || username.isBlank()) {
      throw new IllegalArgumentException("Username cannot be null or empty");
    }
    return followRepository.countFollowers(username);
  }

  public List<String> followingOf(String username) {
    if (username == null || username.isBlank()) {
      throw new IllegalArgumentException("Username cannot be null or empty");
    }
    return followRepository.findFollowing(username);
  }
}
