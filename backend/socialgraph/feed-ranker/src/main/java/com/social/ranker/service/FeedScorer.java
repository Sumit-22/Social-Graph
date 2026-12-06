package com.social.ranker.service;

import com.social.ranker.model.FollowerAffinity;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Feed score = post time in hours + affinity boost.
 *
 * <p>Affinity (0..1) comes from the follow graph:
 * <ul>
 *   <li>0.5 if the author follows the reader back (mutual follow)</li>
 *   <li>up to 0.5 for accounts both of them follow, full at {@code sharedFollowingSaturation}</li>
 * </ul>
 *
 * <p>An affinity of 1.0 ranks a post as if it were {@code affinityBoostHours} newer. Because the
 * score is based on the post time (not on "now"), it never has to be recomputed: feeds stay
 * newest-first, and posts from close connections move up.
 */
@Component
public class FeedScorer {

    static final double MUTUAL_WEIGHT = 0.5;
    static final double SHARED_WEIGHT = 0.5;
    private static final double MS_PER_HOUR = 3_600_000.0;

    private final double affinityBoostHours;
    private final int sharedFollowingSaturation;

    public FeedScorer(@Value("${ranking.affinity-boost-hours:12}") double affinityBoostHours,
                      @Value("${ranking.shared-following-saturation:10}") int sharedFollowingSaturation) {
        if (affinityBoostHours < 0 || sharedFollowingSaturation < 1) {
            throw new IllegalArgumentException("affinity-boost-hours must be >= 0 and shared-following-saturation >= 1");
        }
        this.affinityBoostHours = affinityBoostHours;
        this.sharedFollowingSaturation = sharedFollowingSaturation;
    }

    /** Affinity between a reader and an author, from 0 (no signal) to 1 (strongest). */
    public double affinity(FollowerAffinity f) {
        double mutual = f.mutual() ? 1.0 : 0.0;
        double shared = Math.min(1.0, (double) Math.max(0, f.sharedFollowing()) / sharedFollowingSaturation);
        return MUTUAL_WEIGHT * mutual + SHARED_WEIGHT * shared;
    }

    /** ZSET score for a post in one reader's feed; higher is shown first. */
    public double score(long postTimestampMs, double affinity) {
        return postTimestampMs / MS_PER_HOUR + affinityBoostHours * affinity;
    }
}
