package com.social.ranker.model;

/** One follower of an author, with the graph signals returned by user-service. */
public record FollowerAffinity(String username, boolean mutual, long sharedFollowing) {
}
