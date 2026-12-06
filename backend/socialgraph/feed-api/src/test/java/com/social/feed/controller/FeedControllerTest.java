package com.social.feed.controller;

import com.social.feed.security.JwtTokenProvider;
import com.social.feed.service.FeedService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;

import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Controller-level tests with security filters disabled; FeedService is mocked. */
@WebMvcTest(FeedController.class)
@AutoConfigureMockMvc(addFilters = false)
class FeedControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private FeedService feedService;

    @MockBean
    private JwtTokenProvider jwtTokenProvider;

    @BeforeEach
    void setUp() {
        when(feedService.rankedPostIds(anyString(), anyInt(), anyInt())).thenReturn(List.of());
    }

    @Test
    void getFeedReturnsOkForEmptyFeed() throws Exception {
        mockMvc.perform(get("/feed?userId=user123&limit=10"))
                .andExpect(status().isOk());
    }

    @Test
    void getFeedWithBearerHeaderReturnsOk() throws Exception {
        when(jwtTokenProvider.validateToken(anyString())).thenReturn(true);
        when(jwtTokenProvider.getUserIdFromToken(anyString())).thenReturn("user123");

        mockMvc.perform(
                get("/feed?userId=user123&limit=10")
                        .header("Authorization", "Bearer test.token")
        ).andExpect(status().isOk());
    }
}
