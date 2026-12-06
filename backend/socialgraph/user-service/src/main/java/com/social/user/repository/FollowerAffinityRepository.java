package com.social.user.repository;

import com.social.user.dto.FollowerAffinity;
import org.springframework.data.neo4j.core.Neo4jClient;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;

/** Reads affinity signals for all followers of an author in one Cypher query. */
@Repository
public class FollowerAffinityRepository {

  private static final String QUERY = """
      MATCH (f:UserNode)-[:FOLLOWS]->(a:UserNode {username: $username})
      OPTIONAL MATCH (f)-[:FOLLOWS]->(x:UserNode)<-[:FOLLOWS]-(a)
      WITH a, f, count(DISTINCT x) AS shared
      RETURN f.username AS username,
             EXISTS { (a)-[:FOLLOWS]->(f) } AS mutual,
             shared AS sharedFollowing
      """;

  private final Neo4jClient neo4jClient;

  public FollowerAffinityRepository(Neo4jClient neo4jClient) {
    this.neo4jClient = neo4jClient;
  }

  public List<FollowerAffinity> findFollowersWithAffinity(String username) {
    Collection<FollowerAffinity> rows = neo4jClient.query(QUERY)
        .bind(username).to("username")
        .fetchAs(FollowerAffinity.class)
        .mappedBy((types, r) -> new FollowerAffinity(
            r.get("username").asString(),
            r.get("mutual").asBoolean(),
            r.get("sharedFollowing").asLong()))
        .all();
    return List.copyOf(rows);
  }
}
