package com.soundcloud.SoundCloudUsingSpringBoot.file.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.net.MalformedURLException;
import java.net.URI;
import java.net.URL;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import com.soundcloud.SoundCloudUsingSpringBoot.common.exception.AccessDeniedException;
import com.soundcloud.SoundCloudUsingSpringBoot.common.exception.BadRequestException;
import com.soundcloud.SoundCloudUsingSpringBoot.common.exception.ResourceNotFoundException;
import com.soundcloud.SoundCloudUsingSpringBoot.file.dto.FileResponse;
import com.soundcloud.SoundCloudUsingSpringBoot.file.dto.PresignedUrlResponse;
import com.soundcloud.SoundCloudUsingSpringBoot.file.dto.UploadRequest;
import com.soundcloud.SoundCloudUsingSpringBoot.file.entity.FileStatus;
import com.soundcloud.SoundCloudUsingSpringBoot.file.entity.FileType;
import com.soundcloud.SoundCloudUsingSpringBoot.file.entity.StoredFile;
import com.soundcloud.SoundCloudUsingSpringBoot.file.repository.StoredFileRepository;
import com.soundcloud.SoundCloudUsingSpringBoot.user.entity.User;
import com.soundcloud.SoundCloudUsingSpringBoot.user.repository.UserRepository;

import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectResponse;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import software.amazon.awssdk.services.s3.presigner.model.GetObjectPresignRequest;
import software.amazon.awssdk.services.s3.presigner.model.PresignedGetObjectRequest;
import software.amazon.awssdk.services.s3.presigner.model.PresignedPutObjectRequest;
import software.amazon.awssdk.services.s3.presigner.model.PutObjectPresignRequest;

/**
 * Unit tests for FileStorageServiceImpl.
 *
 * No Spring, no database, no AWS: the four dependencies are fakes (mocks), and
 * each test tells them what to answer. So these tests check the service's LOGIC
 * (checks, order, statuses, errors, what is sent to S3).
 *
 * They can NOT check @Transactional behaviour (that needs Spring and a real
 * database); that is left for the S3 integration test in the backlog.
 *
 * @ExtendWith(MockitoExtension.class) -> turns on @Mock and @InjectMocks below.
 */
@ExtendWith(MockitoExtension.class)
class FileStorageServiceImplTest {

    // Fixed test values, so every test uses the same data.
    private static final String EMAIL = "ana@test.com";
    private static final String BUCKET = "test-bucket";
    private static final Long USER_ID = 7L;
    private static final Long OTHER_USER_ID = 99L;
    private static final Long FILE_ID = 42L;
    private static final Long SIZE = 1024L;
    private static final String CONTENT_TYPE = "audio/mpeg";
    private static final String OBJECT_KEY = "audio/7/test-uuid.mp3";
    private static final String TEST_URL = "https://test-url";
    private static final Instant EXPIRES_AT = Instant.parse("2026-12-21T12:15:00Z");

    // @Mock -> a fake object with the same methods as the real one. By default
    // its methods do nothing and return null / empty; tests set the answers.
    @Mock
    private StoredFileRepository storedFileRepository;

    @Mock
    private UserRepository userRepository;

    @Mock
    private S3Client s3Client;

    @Mock
    private S3Presigner s3Presigner;

    // @InjectMocks -> creates the REAL service and passes the four fakes above
    // into its constructor (the one Lombok's @RequiredArgsConstructor generates).
    @InjectMocks
    private FileStorageServiceImpl service;

    private User user;

    /**
     * Runs before EACH test, so every test starts from the same clean state.
     *
     * Without Spring, nobody fills the @Value fields, so we set them by hand.
     * ReflectionTestUtils.setField can write into a private field from outside.
     */
    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(service, "bucket", BUCKET);
        ReflectionTestUtils.setField(service, "urlExpirationMinutes", 15L);

        user = newUser(USER_ID);
    }

    // ------------------------------------------------------------------
    // Helpers that build test data
    // ------------------------------------------------------------------

    private User newUser(Long id) {
        User newUser = new User();
        newUser.setId(id);
        return newUser;
    }

    // A stored file with the given status and owner; all other fields are fixed.
    private StoredFile newFile(FileStatus status, User owner) {
        StoredFile file = new StoredFile();
        file.setId(FILE_ID);
        file.setObjectKey(OBJECT_KEY);
        file.setOriginalFilename("song.mp3");
        file.setContentType(CONTENT_TYPE);
        file.setFileType(FileType.AUDIO);
        file.setSize(SIZE);
        file.setUploadedBy(owner);
        file.setFileStatus(status);
        return file;
    }

    private UploadRequest validAudioRequest() {
        return new UploadRequest("song.mp3", CONTENT_TYPE, SIZE, FileType.AUDIO);
    }

    // The fake "database" knows our user and the given file.
    private void givenUserAndFile(StoredFile file) {
        when(userRepository.findByEmail(EMAIL)).thenReturn(Optional.of(user));
        when(storedFileRepository.findById(FILE_ID)).thenReturn(Optional.of(file));
    }

    // The fake save() gives back the same object it received (like a real save).
    private void givenSaveReturnsItsArgument() {
        when(storedFileRepository.save(any(StoredFile.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));
    }

    private static URL testUrl() throws MalformedURLException {
        return URI.create(TEST_URL).toURL();
    }

    // ------------------------------------------------------------------
    // startUpload
    // ------------------------------------------------------------------

    // Scenario 1
    @Test
    void shouldSavePendingFileAndReturnUploadUrl() throws Exception {
        // Arrange: the user exists; save() gives the file an id, like the database would.
        when(userRepository.findByEmail(EMAIL)).thenReturn(Optional.of(user));
        when(storedFileRepository.save(any(StoredFile.class))).thenAnswer(invocation -> {
            StoredFile file = invocation.getArgument(0);
            file.setId(FILE_ID);
            return file;
        });

        // The signer returns a fake signed link with our test URL and expiry.
        PresignedPutObjectRequest presigned = mock(PresignedPutObjectRequest.class);
        when(presigned.url()).thenReturn(testUrl());
        when(presigned.expiration()).thenReturn(EXPIRES_AT);
        when(s3Presigner.presignPutObject(any(PutObjectPresignRequest.class))).thenReturn(presigned);

        // Act
        PresignedUrlResponse response = service.startUpload(EMAIL, validAudioRequest());

        // Assert 1: the saved row. An ArgumentCaptor catches the object the
        // service passed to save(), so we can look inside it.
        ArgumentCaptor<StoredFile> fileCaptor = ArgumentCaptor.forClass(StoredFile.class);
        verify(storedFileRepository).save(fileCaptor.capture());
        StoredFile saved = fileCaptor.getValue();

        assertEquals(FileStatus.PENDING_UPLOAD, saved.getFileStatus());
        assertSame(user, saved.getUploadedBy());
        // Key format S5: audio/{userId}/{UUID}.mp3 (a UUID is 36 characters: hex digits and '-').
        assertTrue(saved.getObjectKey().matches("audio/7/[0-9a-f-]{36}\\.mp3"),
                "unexpected key: " + saved.getObjectKey());

        // Assert 2: what was signed. Type and size must be locked into the link (S4).
        ArgumentCaptor<PutObjectPresignRequest> presignCaptor = ArgumentCaptor.forClass(PutObjectPresignRequest.class);
        verify(s3Presigner).presignPutObject(presignCaptor.capture());
        PutObjectRequest put = presignCaptor.getValue().putObjectRequest();

        assertEquals(BUCKET, put.bucket());
        assertEquals(saved.getObjectKey(), put.key());
        assertEquals(CONTENT_TYPE, put.contentType());
        assertEquals(SIZE, put.contentLength());
        assertEquals(Duration.ofMinutes(15), presignCaptor.getValue().signatureDuration());

        // Assert 3: the answer to the client.
        assertEquals(FILE_ID, response.fileId());
        assertEquals(TEST_URL, response.url());
        assertEquals(EXPIRES_AT, response.expiresAt());
    }

    // Scenario 2
    @Test
    void shouldRejectInvalidFileBeforeTouchingDatabase() {
        // An image type declared as AUDIO is not allowed.
        UploadRequest request = new UploadRequest("photo.png", "image/png", SIZE, FileType.AUDIO);

        assertThrows(BadRequestException.class, () -> service.startUpload(EMAIL, request));

        // The check comes first, so nothing else was touched.
        verifyNoInteractions(userRepository, storedFileRepository, s3Presigner);
    }

    // Scenario 3
    @Test
    void shouldThrowNotFoundWhenUploaderDoesNotExist() {
        when(userRepository.findByEmail(EMAIL)).thenReturn(Optional.empty());

        assertThrows(ResourceNotFoundException.class,
                () -> service.startUpload(EMAIL, validAudioRequest()));

        verifyNoInteractions(storedFileRepository, s3Presigner);
    }

    // ------------------------------------------------------------------
    // confirmUpload
    // ------------------------------------------------------------------

    // Scenario 4
    @Test
    void shouldMarkFileReadyWhenS3ObjectMatches() {
        StoredFile file = newFile(FileStatus.PENDING_UPLOAD, user);
        givenUserAndFile(file);
        givenSaveReturnsItsArgument();

        // S3 says: the file is there, with the declared size and type.
        // HeadObjectResponse is a simple data object, so we build a real one.
        when(s3Client.headObject(any(HeadObjectRequest.class))).thenReturn(
                HeadObjectResponse.builder().contentLength(SIZE).contentType(CONTENT_TYPE).build());

        FileResponse response = service.confirmUpload(EMAIL, FILE_ID);

        assertEquals(FileStatus.READY, response.fileStatus());
        verify(storedFileRepository).save(file);

        // We asked S3 about the right file.
        ArgumentCaptor<HeadObjectRequest> headCaptor = ArgumentCaptor.forClass(HeadObjectRequest.class);
        verify(s3Client).headObject(headCaptor.capture());
        assertEquals(BUCKET, headCaptor.getValue().bucket());
        assertEquals(OBJECT_KEY, headCaptor.getValue().key());
    }

    // Scenario 5
    @Test
    void shouldReturnAlreadyReadyFileWithoutAskingS3() {
        givenUserAndFile(newFile(FileStatus.READY, user));

        FileResponse response = service.confirmUpload(EMAIL, FILE_ID);

        assertEquals(FileStatus.READY, response.fileStatus());
        verifyNoInteractions(s3Client);
        verify(storedFileRepository, never()).save(any());
    }

    // Scenario 6
    @Test
    void shouldRejectConfirmWhenFileIsNotInS3() {
        StoredFile file = newFile(FileStatus.PENDING_UPLOAD, user);
        givenUserAndFile(file);

        // S3 says: no file with this key.
        when(s3Client.headObject(any(HeadObjectRequest.class)))
                .thenThrow(NoSuchKeyException.builder().message("missing").build());

        assertThrows(BadRequestException.class, () -> service.confirmUpload(EMAIL, FILE_ID));

        // The client can upload again and retry: nothing changed.
        assertEquals(FileStatus.PENDING_UPLOAD, file.getFileStatus());
        verify(storedFileRepository, never()).save(any());
    }

    // Scenario 7
    @Test
    void shouldRejectConfirmWhenS3SizeDiffers() {
        givenUserAndFile(newFile(FileStatus.PENDING_UPLOAD, user));

        // S3 has one byte more than declared.
        when(s3Client.headObject(any(HeadObjectRequest.class))).thenReturn(
                HeadObjectResponse.builder().contentLength(SIZE + 1).contentType(CONTENT_TYPE).build());

        assertThrows(BadRequestException.class, () -> service.confirmUpload(EMAIL, FILE_ID));

        verify(storedFileRepository, never()).save(any());
    }

    // Scenario 8
    @Test
    void shouldRejectConfirmWhenFileIsBeingDeleted() {
        givenUserAndFile(newFile(FileStatus.PENDING_DELETION, user));

        assertThrows(BadRequestException.class, () -> service.confirmUpload(EMAIL, FILE_ID));

        verifyNoInteractions(s3Client);
    }

    // Scenario 9
    @Test
    void shouldRejectConfirmOfAnotherUsersFile() {
        givenUserAndFile(newFile(FileStatus.PENDING_UPLOAD, newUser(OTHER_USER_ID)));

        assertThrows(AccessDeniedException.class, () -> service.confirmUpload(EMAIL, FILE_ID));

        verifyNoInteractions(s3Client);
        verify(storedFileRepository, never()).save(any());
    }

    // Scenario 10
    @Test
    void shouldThrowNotFoundWhenConfirmingUnknownFile() {
        when(userRepository.findByEmail(EMAIL)).thenReturn(Optional.of(user));
        when(storedFileRepository.findById(FILE_ID)).thenReturn(Optional.empty());

        assertThrows(ResourceNotFoundException.class, () -> service.confirmUpload(EMAIL, FILE_ID));
    }

    // ------------------------------------------------------------------
    // getDownloadUrl
    // ------------------------------------------------------------------

    // Scenario 11
    @Test
    void shouldReturnDownloadUrlForReadyFile() throws Exception {
        when(storedFileRepository.findById(FILE_ID)).thenReturn(Optional.of(newFile(FileStatus.READY, user)));

        PresignedGetObjectRequest presigned = mock(PresignedGetObjectRequest.class);
        when(presigned.url()).thenReturn(testUrl());
        when(presigned.expiration()).thenReturn(EXPIRES_AT);
        when(s3Presigner.presignGetObject(any(GetObjectPresignRequest.class))).thenReturn(presigned);

        PresignedUrlResponse response = service.getDownloadUrl(FILE_ID);

        // The link was signed for the right file.
        ArgumentCaptor<GetObjectPresignRequest> presignCaptor = ArgumentCaptor.forClass(GetObjectPresignRequest.class);
        verify(s3Presigner).presignGetObject(presignCaptor.capture());
        GetObjectRequest get = presignCaptor.getValue().getObjectRequest();
        assertEquals(BUCKET, get.bucket());
        assertEquals(OBJECT_KEY, get.key());

        assertEquals(FILE_ID, response.fileId());
        assertEquals(TEST_URL, response.url());
        assertEquals(EXPIRES_AT, response.expiresAt());
    }

    // Scenario 12
    @Test
    void shouldRejectDownloadWhenFileIsNotReady() {
        when(storedFileRepository.findById(FILE_ID))
                .thenReturn(Optional.of(newFile(FileStatus.PENDING_UPLOAD, user)));

        assertThrows(BadRequestException.class, () -> service.getDownloadUrl(FILE_ID));

        verifyNoInteractions(s3Presigner);
    }

    // ------------------------------------------------------------------
    // delete
    // ------------------------------------------------------------------

    // Scenario 13
    @Test
    void shouldMarkThenDeleteFromS3ThenDeleteRow() {
        StoredFile file = newFile(FileStatus.READY, user);
        givenUserAndFile(file);
        givenSaveReturnsItsArgument();

        service.delete(EMAIL, FILE_ID);

        // InOrder checks that the calls happened in exactly this order (S12).
        InOrder inOrder = inOrder(storedFileRepository, s3Client);
        inOrder.verify(storedFileRepository).save(file);

        ArgumentCaptor<DeleteObjectRequest> deleteCaptor = ArgumentCaptor.forClass(DeleteObjectRequest.class);
        inOrder.verify(s3Client).deleteObject(deleteCaptor.capture());

        inOrder.verify(storedFileRepository).delete(file);

        assertEquals(FileStatus.PENDING_DELETION, file.getFileStatus());
        assertEquals(BUCKET, deleteCaptor.getValue().bucket());
        assertEquals(OBJECT_KEY, deleteCaptor.getValue().key());
    }

    // Scenario 14
    @Test
    void shouldKeepMarkedRowWhenS3DeleteFails() {
        StoredFile file = newFile(FileStatus.READY, user);
        givenUserAndFile(file);
        givenSaveReturnsItsArgument();

        // S3 fails (e.g. no connection).
        when(s3Client.deleteObject(any(DeleteObjectRequest.class)))
                .thenThrow(S3Exception.builder().message("connection lost").build());

        // The error goes up to the caller (it will become a 500).
        assertThrows(S3Exception.class, () -> service.delete(EMAIL, FILE_ID));

        // The mark was saved first, and the row was NOT deleted: delete can be retried.
        verify(storedFileRepository).save(file);
        assertEquals(FileStatus.PENDING_DELETION, file.getFileStatus());
        verify(storedFileRepository, never()).delete(any());
    }

    // Scenario 15
    @Test
    void shouldFinishDeleteOnRetryWithoutSavingAgain() {
        // A previous attempt already left the mark.
        StoredFile file = newFile(FileStatus.PENDING_DELETION, user);
        givenUserAndFile(file);

        service.delete(EMAIL, FILE_ID);

        verify(storedFileRepository, never()).save(any());
        verify(s3Client).deleteObject(any(DeleteObjectRequest.class));
        verify(storedFileRepository).delete(file);
    }

    // Scenario 16
    @Test
    void shouldRejectDeleteOfAnotherUsersFile() {
        givenUserAndFile(newFile(FileStatus.READY, newUser(OTHER_USER_ID)));

        assertThrows(AccessDeniedException.class, () -> service.delete(EMAIL, FILE_ID));

        // Nothing was changed or deleted anywhere.
        verifyNoInteractions(s3Client);
        verify(storedFileRepository, never()).save(any());
        verify(storedFileRepository, never()).delete(any());
    }
}
