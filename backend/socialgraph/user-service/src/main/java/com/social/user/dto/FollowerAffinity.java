package com.social.user.dto;

/**
 * Graph signals for one follower of an author, used by feed-ranker to compute affinity.
 *
 * @param username        the follower
 * @param mutual          the author follows this follower back
 * @param sharedFollowing number of accounts both the follower and the author follow
 */
public record FollowerAffinity(String username, boolean mutual, long sharedFollowing) {
}
