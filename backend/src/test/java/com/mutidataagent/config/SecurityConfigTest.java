package com.mutidataagent.config;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = SecurityProbeController.class)
@Import(SecurityConfig.class)
@ActiveProfiles("security-test")
@TestPropertySource(properties = {
        "app.auth.token=user-tok",
        "app.auth.admin-token=admin-tok"
})
class SecurityConfigTest {

    @Autowired
    private MockMvc mockMvc;

    @Test
    void healthIsPublic() throws Exception {
        mockMvc.perform(get("/api/health"))
                .andExpect(status().isOk());
    }

    @Test
    void corsPreflightIsPermitted() throws Exception {
        mockMvc.perform(options("/api/ask")
                        .header("Origin", "http://localhost:5173")
                        .header("Access-Control-Request-Method", "POST"))
                .andExpect(status().isOk());
    }

    @Test
    void userEndpointWithoutTokenIs401() throws Exception {
        mockMvc.perform(post("/api/ask"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
    }

    @Test
    void userEndpointAcceptsUserToken() throws Exception {
        mockMvc.perform(post("/api/ask").header("Authorization", "Bearer user-tok"))
                .andExpect(status().isOk());
    }

    @Test
    void userEndpointAcceptsAdminToken() throws Exception {
        mockMvc.perform(post("/api/ask").header("Authorization", "Bearer admin-tok"))
                .andExpect(status().isOk());
    }

    @Test
    void documentListIsUserScope() throws Exception {
        mockMvc.perform(get("/api/documents"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/documents").header("Authorization", "Bearer user-tok"))
                .andExpect(status().isOk());
    }

    @Test
    void adminEndpointRejectsUserToken() throws Exception {
        mockMvc.perform(get("/api/llm/settings").header("Authorization", "Bearer user-tok"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
    }

    @Test
    void adminEndpointAcceptsAdminToken() throws Exception {
        mockMvc.perform(get("/api/llm/settings").header("Authorization", "Bearer admin-tok"))
                .andExpect(status().isOk());
        mockMvc.perform(put("/api/llm/settings").header("Authorization", "Bearer admin-tok"))
                .andExpect(status().isOk());
    }

    @Test
    void uploadRequiresAdmin() throws Exception {
        mockMvc.perform(post("/api/documents").header("Authorization", "Bearer user-tok"))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/documents").header("Authorization", "Bearer admin-tok"))
                .andExpect(status().isOk());
    }

    @Test
    void deleteRequiresAdmin() throws Exception {
        mockMvc.perform(delete("/api/documents/1").header("Authorization", "Bearer user-tok"))
                .andExpect(status().isForbidden());
        mockMvc.perform(delete("/api/documents/1").header("Authorization", "Bearer admin-tok"))
                .andExpect(status().isOk());
    }
}