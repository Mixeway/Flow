package io.mixeway.mixewayflowapi.api.stats.v2;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.mixeway.mixewayflowapi.config.TestConfig;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Transactional;

import java.security.Principal;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The filters arrive as query parameters: lists separated by commas, enums by name, dates as ISO days.
 * The fixture user {@code manager} belongs to teams 2 and 3.
 */
@SpringBootTest
@ActiveProfiles("ut")
@Import(TestConfig.class)
@Transactional
class StatsV2HttpTest {

    private final Principal manager = () -> "manager";

    @Autowired
    private StatsV2Controller controller;
    /** Writes the answers as the application does, dates as ISO days. */
    @Autowired
    private ObjectMapper objectMapper;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.standaloneSetup(controller)
                .setMessageConverters(new MappingJackson2HttpMessageConverter(objectMapper))
                .build();
    }

    @Test
    void filtersAreReadFromTheQuery() throws Exception {
        mockMvc.perform(get("/api/v2/stats/overview").principal(manager)
                        .param("from", "2024-01-01").param("to", "2026-11-30")
                        .param("teamIds", "2,3").param("sources", "SAST,IAC").param("severities", "HIGH,LOW")
                        .param("branch", "DEFAULT").param("exploitableOnly", "false"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.from").value("2024-01-01"))
                .andExpect(jsonPath("$.to").value("2026-11-30"))
                .andExpect(jsonPath("$.open.total").isNumber());
    }

    @Test
    void teamOutsideTheScopeIsNotFound() throws Exception {
        mockMvc.perform(get("/api/v2/stats/breakdown").principal(manager).param("dimension", "TEAM").param("teamIds", "1"))
                .andExpect(status().isNotFound());
    }

    @Test
    void unknownValuesAreRejected() throws Exception {
        mockMvc.perform(get("/api/v2/stats/trend").principal(manager).param("metric", "SOMETHING"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(get("/api/v2/stats/overview").principal(manager).param("from", "2026-12-01").param("to", "2026-11-01"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void rankingIsAList() throws Exception {
        mockMvc.perform(get("/api/v2/stats/breakdown").principal(manager).param("dimension", "REPOSITORY").param("sort", "OPEN"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$").isArray());
    }
}
