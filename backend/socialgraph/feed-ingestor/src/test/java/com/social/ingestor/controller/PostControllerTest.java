package com.social.ingestor.controller;
import com.social.ingestor.kafka.PostEvent;
import com.social.ingestor.model.Post;
import com.social.ingestor.repo.PostRepository;
import com.social.ingestor.security.JwtTokenProvider;
import com.social.ingestor.security.SecurityConfig;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.http.MediaType;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(PostController.class)
@Import(SecurityConfig.class)
public class PostControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private PostRepository postRepository;

    @MockBean
    private KafkaTemplate<String, PostEvent> kafkaTemplate;

    @MockBean
    private JwtTokenProvider jwtTokenProvider;

    @MockBean
    private UserDetailsService userDetailsService;

    @Test
    public void testCreatePostWithoutAuth() throws Exception {
        mockMvc.perform(post("/post/create")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"authorId\":\"user123\",\"content\":\"Hello world\"}"))
                .andExpect(status().isForbidden());
    }

    @Test
    public void testCreatePostWithValidAuth() throws Exception {
        when(jwtTokenProvider.validateToken(anyString())).thenReturn(true);
        when(jwtTokenProvider.getUserIdFromToken(anyString())).thenReturn("user123");
        when(postRepository.save(any(Post.class))).thenAnswer(invocation -> {
            Post post = invocation.getArgument(0);
            post.setTimestamp(System.currentTimeMillis());
            post.setId(1L);
            return post;
        });

        mockMvc.perform(post("/post/create")
                        .header("Authorization", "Bearer valid.jwt.token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"authorId\":\"user123\",\"content\":\"Hello world\"}"))
                .andExpect(status().isOk());
    }
}
//https://www.linkedin.com/posts/jiyasilawat_hiring-sdejobs-softwareengineer-activity-7415268071961001984-7fhZ?utm_source=social_share_send&utm_medium=member_desktop_web&rcm=ACoAADZJwgUBUV_yhKm__MPkWb2-vyuRGXIu1xI

//https://www.linkedin.com/posts/alexxubyte_systemdesign-coding-interviewtips-activity-7415803959824535552--RiX?utm_source=social_share_send&utm_medium=member_desktop_web&rcm=ACoAADZJwgUBUV_yhKm__MPkWb2-vyuRGXIu1xI