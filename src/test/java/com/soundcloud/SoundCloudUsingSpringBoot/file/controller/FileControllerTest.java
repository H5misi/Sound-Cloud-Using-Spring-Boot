package com.soundcloud.SoundCloudUsingSpringBoot.file.controller;

import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.time.LocalDateTime;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import com.soundcloud.SoundCloudUsingSpringBoot.common.exception.AccessDeniedException;
import com.soundcloud.SoundCloudUsingSpringBoot.common.exception.BadRequestException;
import com.soundcloud.SoundCloudUsingSpringBoot.common.exception.ResourceNotFoundException;
import com.soundcloud.SoundCloudUsingSpringBoot.file.dto.FileResponse;
import com.soundcloud.SoundCloudUsingSpringBoot.file.dto.PresignedUrlResponse;
import com.soundcloud.SoundCloudUsingSpringBoot.file.dto.UploadRequest;
import com.soundcloud.SoundCloudUsingSpringBoot.file.entity.FileStatus;
import com.soundcloud.SoundCloudUsingSpringBoot.file.entity.FileType;
import com.soundcloud.SoundCloudUsingSpringBoot.file.service.FileStorageService;
import com.soundcloud.SoundCloudUsingSpringBoot.security.CustomUserDetailsService;
import com.soundcloud.SoundCloudUsingSpringBoot.security.JwtService;

/**
 * HTTP tests for FileController.
 *
 * @WebMvcTest(FileController.class) -> starts ONLY the web part of the app:
 *          this controller, GlobalExceptionHandler, @Valid and Jackson (the JSON
 *          writer). No database, no S3. So we check addresses, status codes,
 *          the JSON format and error answers, which the service tests could not.
 *
 * @AutoConfigureMockMvc(addFilters = false) -> security checks are switched off;
 *          each request says who is logged in with .principal(...) instead.
 *          ("Not logged in -> 401" is SecurityConfig's job and is not tested here.)
 *
 * The service is a fake (@MockitoBean): its logic is already covered by
 * FileStorageServiceImplTest. Here we only tell it what to return or throw.
 */
@WebMvcTest(FileController.class)
@AutoConfigureMockMvc(addFilters = false)
class FileControllerTest {

    private static final String EMAIL = "ana@test.com";
    private static final Long FILE_ID = 42L;

    // The JSON a real app would send to start an upload (a Java "text block").
    private static final String VALID_UPLOAD_BODY = """
            {
              "originalFilename": "song.mp3",
              "contentType": "audio/mpeg",
              "size": 1024,
              "fileType": "AUDIO"
            }
            """;

    // MockMvc sends fake HTTP requests to the controller (no real server needed).
    @Autowired
    private MockMvc mockMvc;

    // @MockitoBean -> a fake placed INSIDE the started Spring part, replacing the real bean.
    @MockitoBean
    private FileStorageService fileStorageService;

    // Not used by these tests: they only exist so the project's JWT login filter
    // bean can be created by the slice (same as UserControllerTest).
    @MockitoBean
    private JwtService jwtService;

    @MockitoBean
    private CustomUserDetailsService customUserDetailsService;

    // "Who is logged in" for a request: the name is the email, like in the real app.
    private UsernamePasswordAuthenticationToken loggedInUser() {
        return new UsernamePasswordAuthenticationToken(EMAIL, null);
    }

    // ------------------------------------------------------------------
    // POST /files
    // ------------------------------------------------------------------

    // Scenario 1
    @Test
    void shouldStartUploadAndReturnCreated() throws Exception {
        // The fake service answers with a fixed upload link.
        when(fileStorageService.startUpload(eq(EMAIL), any(UploadRequest.class)))
                .thenReturn(new PresignedUrlResponse(
                        FILE_ID, "https://test-url", Instant.parse("2026-12-25T12:15:00Z")));

        mockMvc.perform(post("/files")
                        .principal(loggedInUser())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(VALID_UPLOAD_BODY))
                .andExpect(status().isCreated())                       // 201
                .andExpect(jsonPath("$.fileId").value(42))
                .andExpect(jsonPath("$.url").value("https://test-url"))
                // D7: Instant is written as text in UTC, ending with "Z".
                .andExpect(jsonPath("$.expiresAt").value("2026-12-25T12:15:00Z"));

        // The controller passed the logged-in email and the body, unchanged.
        verify(fileStorageService).startUpload(EMAIL,
                new UploadRequest("song.mp3", "audio/mpeg", 1024L, FileType.AUDIO));
    }

    // Scenario 2
    @Test
    void shouldReturnFieldErrorsForEmptyUploadBody() throws Exception {
        mockMvc.perform(post("/files")
                        .principal(loggedInUser())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isBadRequest())                    // 400
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.message", containsString("contentType: must not be blank")))
                .andExpect(jsonPath("$.message", containsString("fileType: must not be null")))
                .andExpect(jsonPath("$.message", containsString("originalFilename: must not be blank")))
                .andExpect(jsonPath("$.message", containsString("size: must not be null")));

        // @Valid stopped the request before our method ran.
        verifyNoInteractions(fileStorageService);
    }

    // Scenario 3
    @Test
    void shouldReturnBadRequestWhenServiceRejectsFile() throws Exception {
        when(fileStorageService.startUpload(eq(EMAIL), any(UploadRequest.class)))
                .thenThrow(new BadRequestException("Unsupported audio content type: image/png"));

        mockMvc.perform(post("/files")
                        .principal(loggedInUser())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(VALID_UPLOAD_BODY))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Unsupported audio content type: image/png"));
    }

    // ------------------------------------------------------------------
    // POST /files/{id}/confirm
    // ------------------------------------------------------------------

    // Scenario 4
    @Test
    void shouldConfirmUploadAndReturnReadyFile() throws Exception {
        when(fileStorageService.confirmUpload(EMAIL, FILE_ID)).thenReturn(new FileResponse(
                FILE_ID, "song.mp3", "audio/mpeg", FileType.AUDIO, 1024L, FileStatus.READY,
                LocalDateTime.of(2026, 12, 25, 12, 0)));

        mockMvc.perform(post("/files/42/confirm").principal(loggedInUser()))
                .andExpect(status().isOk())                            // 200
                .andExpect(jsonPath("$.id").value(42))
                .andExpect(jsonPath("$.fileStatus").value("READY"));

        // {id} in the address reached the service as the number 42.
        verify(fileStorageService).confirmUpload(EMAIL, FILE_ID);
    }

    // Scenario 5
    @Test
    void shouldReturnForbiddenWhenConfirmingAnotherUsersFile() throws Exception {
        when(fileStorageService.confirmUpload(EMAIL, FILE_ID))
                .thenThrow(new AccessDeniedException("You do not have permission to modify this file"));

        mockMvc.perform(post("/files/42/confirm").principal(loggedInUser()))
                .andExpect(status().isForbidden())                     // 403
                .andExpect(jsonPath("$.status").value(403));
    }

    // Scenario 6
    @Test
    void shouldReturnNotFoundWhenConfirmingUnknownFile() throws Exception {
        when(fileStorageService.confirmUpload(EMAIL, FILE_ID))
                .thenThrow(new ResourceNotFoundException("File", FILE_ID));

        mockMvc.perform(post("/files/42/confirm").principal(loggedInUser()))
                .andExpect(status().isNotFound())                      // 404
                .andExpect(jsonPath("$.status").value(404));
    }

    // Scenario 7
    @Test
    void shouldReturnBadRequestForNonNumericId() throws Exception {
        mockMvc.perform(post("/files/abc/confirm").principal(loggedInUser()))
                .andExpect(status().isBadRequest());

        // "abc" can't become a Long, so our method never ran.
        verifyNoInteractions(fileStorageService);
    }

    // ------------------------------------------------------------------
    // DELETE /files/{id}
    // ------------------------------------------------------------------

    // Scenario 8
    @Test
    void shouldDeleteFileAndReturnNoContent() throws Exception {
        // delete() returns nothing, so the fake needs no answer: by default it does nothing.
        mockMvc.perform(delete("/files/42").principal(loggedInUser()))
                .andExpect(status().isNoContent())                     // 204
                .andExpect(content().string(""));                      // no body

        verify(fileStorageService).delete(EMAIL, FILE_ID);
    }

    // ------------------------------------------------------------------
    // Decision C3: no download address over HTTP
    // ------------------------------------------------------------------

    // Scenario 9
    @Test
    void shouldNotExposeDownloadUrlEndpoint() throws Exception {
        // If someone adds a download endpoint by mistake, this test fails.
        mockMvc.perform(get("/files/42/download-url").principal(loggedInUser()))
                .andExpect(status().isNotFound());

        verifyNoInteractions(fileStorageService);
    }
}
