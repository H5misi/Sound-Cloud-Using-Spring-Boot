package com.soundcloud.SoundCloudUsingSpringBoot.common.exception;

import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

/**
 * Regression tests for GlobalExceptionHandler.
 *
 * Standalone MockMvc: only the test controller below and the handler are loaded
 * (no database, security, or S3), so these tests exercise the handler alone.
 */
class GlobalExceptionHandlerTest {

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders
                .standaloneSetup(new TestController())
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    // ===== Spring MVC client errors (previously all returned 500) =====

    @Test
    void shouldReturn400WithFieldErrorsWhenValidationFails() throws Exception {
        mockMvc.perform(post("/test")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.message").value(containsString("name: must not be blank")))
                .andExpect(jsonPath("$.message").value(containsString("type: must not be null")));
    }

    @Test
    void shouldReturn400WhenJsonIsMalformed() throws Exception {
        mockMvc.perform(post("/test")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{bad"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400));
    }

    @Test
    void shouldReturn400WhenEnumValueIsUnknown() throws Exception {
        mockMvc.perform(post("/test")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"x\",\"type\":\"UNKNOWN\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400));
    }

    @Test
    void shouldReturn405WithAllowHeaderWhenMethodIsNotSupported() throws Exception {
        mockMvc.perform(get("/test"))
                .andExpect(status().isMethodNotAllowed())
                .andExpect(header().string("Allow", containsString("POST")))
                .andExpect(jsonPath("$.status").value(405));
    }

    // ===== Existing behavior that must not change =====

    @Test
    void shouldStillHandleCustomBadRequestException() throws Exception {
        mockMvc.perform(get("/test/bad-request"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("custom bad request"));
    }

    @Test
    void shouldStillReturnGeneric500ForUnexpectedErrors() throws Exception {
        mockMvc.perform(get("/test/unexpected"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.status").value(500))
                .andExpect(jsonPath("$.message").value("An unexpected error occurred"));
    }

    // ===== Minimal controller used only by these tests =====

    enum TestType {
        VALID
    }

    record TestRequest(@NotBlank String name, @NotNull TestType type) {
    }

    @RestController
    static class TestController {

        @PostMapping("/test")
        void create(@Valid @RequestBody TestRequest request) {
        }

        @GetMapping("/test/bad-request")
        void badRequest() {
            throw new BadRequestException("custom bad request");
        }

        @GetMapping("/test/unexpected")
        void unexpected() {
            throw new IllegalStateException("internal detail that must not leak");
        }
    }
}
