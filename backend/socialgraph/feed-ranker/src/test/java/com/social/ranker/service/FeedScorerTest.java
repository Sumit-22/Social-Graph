package com.social.ranker.service;

import com.social.ranker.model.FollowerAffinity;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Plain unit test for the ranking formula; no Spring context. */
class FeedScorerTest {

    private static final long HOUR = 3_600_000L;
    private final FeedScorer scorer = new FeedScorer(12, 10);

    @Test
    void noSignalGivesZeroAffinity() {
        assertEquals(0.0, scorer.affinity(new FollowerAffinity("a", false, 0)), 1e-9);
    }

    @Test
    void mutualFollowGivesHalf() {
        assertEquals(0.5, scorer.affinity(new FollowerAffinity("a", true, 0)), 1e-9);
    }

    @Test
    void sharedFollowingGrowsAndCapsAtSaturation() {
        assertEquals(0.25, scorer.affinity(new FollowerAffinity("a", false, 5)), 1e-9);
        assertEquals(0.5, scorer.affinity(new FollowerAffinity("a", false, 10)), 1e-9);
        assertEquals(0.5, scorer.affinity(new FollowerAffinity("a", false, 500)), 1e-9);
    }

    @Test
    void strongestSignalGivesOne() {
        assertEquals(1.0, scorer.affinity(new FollowerAffinity("a", true, 10)), 1e-9);
    }

    @Test
    void newerPostRanksHigherAtEqualAffinity() {
        long t = 1_800_000_000_000L;
        assertTrue(scorer.score(t + HOUR, 0.5) > scorer.score(t, 0.5));
    }

    @Test
    void closeConnectionOutranksSlightlyNewerPostFromStranger() {
        long t = 1_800_000_000_000L;
        double friendPost = scorer.score(t, 1.0);             // boosted by 12h
        double strangerPost = scorer.score(t + 6 * HOUR, 0.0); // 6h newer, no affinity
        assertTrue(friendPost > strangerPost);
    }

    @Test
    void boostIsLimitedSoMuchNewerPostsStillWin() {
        long t = 1_800_000_000_000L;
        double oldFriendPost = scorer.score(t, 1.0);
        double newStrangerPost = scorer.score(t + 24 * HOUR, 0.0);
        assertTrue(newStrangerPost > oldFriendPost);
    }

    @Test
    void rejectsInvalidConfig() {
        assertThrows(IllegalArgumentException.class, () -> new FeedScorer(-1, 10));
        assertThrows(IllegalArgumentException.class, () -> new FeedScorer(12, 0));
    }
}
