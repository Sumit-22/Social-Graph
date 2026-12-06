package com.social.ingestor.controller;

import com.social.ingestor.kafka.PostEvent;
import com.social.ingestor.model.Post;
import com.social.ingestor.repo.PostRepository;
import com.social.ingestor.security.JwtAuthenticationFilter;
import com.social.ingestor.security.JwtTokenProvider;
import com.social.ingestor.security.SecurityConfig;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.charset.StandardCharsets;
import java.util.Date;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(PostController.class)
@Import({SecurityConfig.class, JwtAuthenticationFilter.class, JwtTokenProvider.class})
@TestPropertySource(properties =
        "jwt.secret=this-is-a-very-long-secret-key-for-testing-purposes-that-meets-hs512-requirements-of-64-bytes-at-least")
public class PostControllerTest {

    private static final String BODY = "{\"authorId\":\"user123\",\"content\":\"Hello world\"}";

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private PostRepository postRepository;

    @MockBean
    private KafkaTemplate<String, PostEvent> kafkaTemplate;

    @Value("${jwt.secret}")
    private String jwtSecret;

    private String token() {
        return Jwts.builder()
                .subject("user123")
                .issuedAt(new Date())
                .expiration(new Date(System.currentTimeMillis() + 60_000))
                .signWith(Keys.hmacShaKeyFor(jwtSecret.getBytes(StandardCharsets.UTF_8)))
                .compact();
    }

    @Test
    public void testCreatePostWithoutAuthIsRejected() throws Exception {
        mockMvc.perform(post("/post/create")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(BODY))
                .andExpect(status().isForbidden());
    }

    @Test
    public void testCreatePostWithValidAuth() throws Exception {
        when(postRepository.save(any(Post.class))).thenAnswer(inv -> inv.getArgument(0));

        mockMvc.perform(post("/post/create")
                        .header("Authorization", "Bearer " + token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(BODY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.authorId").value("user123"));

        verify(kafkaTemplate).send(eq("post-created"), any(PostEvent.class));
    }

    @Test
    public void testCreatePostWithoutAuthorIsBadRequest() throws Exception {
        mockMvc.perform(post("/post/create")
                        .header("Authorization", "Bearer " + token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"content\":\"no author\"}"))
                .andExpect(status().isBadRequest());
    }
}
