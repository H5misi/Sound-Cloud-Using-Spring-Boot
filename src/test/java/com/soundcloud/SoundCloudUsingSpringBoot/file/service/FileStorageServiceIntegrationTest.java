package com.soundcloud.SoundCloudUsingSpringBoot.file.service;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;

import com.soundcloud.SoundCloudUsingSpringBoot.common.exception.BadRequestException;
import com.soundcloud.SoundCloudUsingSpringBoot.file.dto.FileResponse;
import com.soundcloud.SoundCloudUsingSpringBoot.file.dto.PresignedUrlResponse;
import com.soundcloud.SoundCloudUsingSpringBoot.file.dto.UploadRequest;
import com.soundcloud.SoundCloudUsingSpringBoot.file.entity.FileStatus;
import com.soundcloud.SoundCloudUsingSpringBoot.file.entity.FileType;
import com.soundcloud.SoundCloudUsingSpringBoot.file.repository.StoredFileRepository;
import com.soundcloud.SoundCloudUsingSpringBoot.user.entity.AccountType;
import com.soundcloud.SoundCloudUsingSpringBoot.user.entity.ProfileVisibility;
import com.soundcloud.SoundCloudUsingSpringBoot.user.entity.SuspensionStatus;
import com.soundcloud.SoundCloudUsingSpringBoot.user.entity.User;
import com.soundcloud.SoundCloudUsingSpringBoot.user.entity.VerificationStatus;
import com.soundcloud.SoundCloudUsingSpringBoot.user.repository.UserRepository;

import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;

/**
 * Integration test: the REAL S3 bucket, the REAL database, the REAL Spring app.
 * Nothing is faked. It proves what the unit tests could not: that the AWS keys,
 * region and bucket work, that S3 accepts our signed links, and that S3 itself
 * enforces the declared content type (decision S4).
 *
 * @Tag("integration") -> skipped by ./gradlew test; run it with ./gradlew integrationTest
 *          (it needs the internet, the AWS values in .env and the running database).
 *
 * @SpringBootTest -> starts the whole application, like the contextLoads test.
 *
 * Every test creates a throwaway user, and @AfterEach always removes that user's
 * files (database rows AND S3 objects) and the user, even if the test failed.
 */
@Tag("integration")
@SpringBootTest
class FileStorageServiceIntegrationTest {

    // A tiny made-up "file". S3 doesn't look inside the bytes, and our checks only
    // look at the declared type and size, so this is enough.
    private static final byte[] FILE_BYTES = "integration-test-audio-bytes".getBytes(StandardCharsets.UTF_8);
    private static final String CONTENT_TYPE = "audio/mpeg";

    @Autowired
    private FileStorageService fileStorageService;

    @Autowired
    private StoredFileRepository storedFileRepository;

    @Autowired
    private UserRepository userRepository;

    // The real S3 client from S3Config: used to look at S3 directly and to clean up.
    @Autowired
    private S3Client s3Client;

    @Value("${aws.s3.bucket}")
    private String bucket;

    // Java's built-in HTTP client: the test plays the app's part (PUT to / GET from S3).
    private final HttpClient httpClient = HttpClient.newHttpClient();

    private User user;

    // Ids of every file this test started, so @AfterEach can clean them up.
    private final List<Long> createdFileIds = new ArrayList<>();

    /**
     * Creates a throwaway user with a random email and username, so it can never
     * clash with a real user. Only the required fields are filled.
     */
    @BeforeEach
    void createThrowawayUser() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);

        user = userRepository.save(User.builder()
                .username("it-" + suffix)
                .email("it-" + suffix + "@test.local")
                .password("not-used")
                .displayName("Integration Test")
                .accountType(AccountType.LISTENER)
                .profileVisibility(ProfileVisibility.PRIVATE)
                .verificationStatus(VerificationStatus.VERIFIED)
                .suspensionStatus(SuspensionStatus.ACTIVE)
                .build());
    }

    /**
     * Always runs after each test, even a failed one.
     * Order matters: a file row points to its user, so files go first, then the user.
     * deleteObject on a key that is already gone still succeeds, so this is safe.
     *
     * try/finally: even if S3 refuses the delete (e.g. missing permissions), the
     * database row and the user are still removed, so no test data is left behind.
     * The S3 error is not hidden: it still fails the test after the cleanup.
     */
    @AfterEach
    void cleanUp() {
        try {
            for (Long fileId : createdFileIds) {
                storedFileRepository.findById(fileId).ifPresent(file -> {
                    try {
                        s3Client.deleteObject(request -> request.bucket(bucket).key(file.getObjectKey()));
                    } finally {
                        storedFileRepository.delete(file);
                    }
                });
            }
        } finally {
            userRepository.delete(user);
        }
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    // Step 1 of the flow: ask our service for an upload link (and remember the id for cleanup).
    private PresignedUrlResponse startUpload() {
        PresignedUrlResponse upload = fileStorageService.startUpload(user.getEmail(),
                new UploadRequest("it-song.mp3", CONTENT_TYPE, (long) FILE_BYTES.length, FileType.AUDIO));

        createdFileIds.add(upload.fileId());
        return upload;
    }

    // Step 2 of the flow, done by the app in real life: PUT the bytes straight to S3.
    // Returns S3's status code (200 = accepted).
    private int putToS3(String url, String contentType) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .header("Content-Type", contentType)
                .PUT(HttpRequest.BodyPublishers.ofByteArray(FILE_BYTES))
                .build();

        return httpClient.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
    }

    private FileStatus statusInDatabase(Long fileId) {
        return storedFileRepository.findById(fileId).orElseThrow().getFileStatus();
    }

    // ------------------------------------------------------------------
    // Test 1: the full flow, start to delete
    // ------------------------------------------------------------------

    @Test
    void shouldUploadConfirmDownloadAndDeleteAgainstRealS3() throws Exception {
        // 1. Start: a PENDING_UPLOAD row in the real database, and a signed link.
        PresignedUrlResponse upload = startUpload();
        Long fileId = upload.fileId();
        assertEquals(FileStatus.PENDING_UPLOAD, statusInDatabase(fileId));

        // 2. Upload the bytes to the real S3 with the link: S3 must accept our signature.
        assertEquals(200, putToS3(upload.url(), CONTENT_TYPE));

        // 3. Confirm: our service asks the real S3 (HeadObject) and marks the file READY.
        FileResponse confirmed = fileStorageService.confirmUpload(user.getEmail(), fileId);
        assertEquals(FileStatus.READY, confirmed.fileStatus());
        assertEquals(FileStatus.READY, statusInDatabase(fileId));

        // 4. Download with a signed GET link: the bytes must be exactly what we uploaded.
        PresignedUrlResponse download = fileStorageService.getDownloadUrl(fileId);
        HttpResponse<byte[]> downloaded = httpClient.send(
                HttpRequest.newBuilder(URI.create(download.url())).GET().build(),
                HttpResponse.BodyHandlers.ofByteArray());

        assertEquals(200, downloaded.statusCode());
        assertArrayEquals(FILE_BYTES, downloaded.body());

        // 5. Delete: the row is gone from the database AND the object is gone from S3.
        String objectKey = storedFileRepository.findById(fileId).orElseThrow().getObjectKey();

        fileStorageService.delete(user.getEmail(), fileId);

        assertTrue(storedFileRepository.findById(fileId).isEmpty());
        assertThrows(NoSuchKeyException.class,
                () -> s3Client.headObject(request -> request.bucket(bucket).key(objectKey)));
    }

    // ------------------------------------------------------------------
    // Test 2: confirming before uploading
    // ------------------------------------------------------------------

    /**
     * Proves the IAM decision from Step 2: thanks to s3:ListBucket, a missing file
     * makes S3 answer 404 (our service turns it into a clear 400), not 403 (which
     * would surface as an S3Exception and fail this test).
     */
    @Test
    void shouldRejectConfirmWhenNothingWasUploaded() {
        PresignedUrlResponse upload = startUpload();

        BadRequestException exception = assertThrows(BadRequestException.class,
                () -> fileStorageService.confirmUpload(user.getEmail(), upload.fileId()));

        assertEquals("File has not been uploaded", exception.getMessage());
        // Nothing changed: the client could still upload and confirm again.
        assertEquals(FileStatus.PENDING_UPLOAD, statusInDatabase(upload.fileId()));
    }

    // ------------------------------------------------------------------
    // Test 3: uploading with a different type than declared
    // ------------------------------------------------------------------

    /**
     * Proves decision S4: the declared type is locked into the signed link, so the
     * REAL S3 refuses an upload with another type (403 = signature does not match).
     */
    @Test
    void shouldLetS3RejectUploadWithDifferentContentType() throws Exception {
        PresignedUrlResponse upload = startUpload();   // declared as audio/mpeg

        int status = putToS3(upload.url(), "audio/wav");  // but sent as audio/wav

        assertEquals(403, status);
        assertEquals(FileStatus.PENDING_UPLOAD, statusInDatabase(upload.fileId()));
    }
}
