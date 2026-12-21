package com.soundcloud.SoundCloudUsingSpringBoot.file.service;

import com.soundcloud.SoundCloudUsingSpringBoot.file.dto.FileResponse;
import com.soundcloud.SoundCloudUsingSpringBoot.file.dto.PresignedUrlResponse;
import com.soundcloud.SoundCloudUsingSpringBoot.file.dto.UploadRequest;

/**
 * Handles files stored in S3 (audio and images).
 *
 * Other parts of the app (the controller, and later Tracks and Users) depend on
 * this interface, not on the implementation class.
 *
 * Methods are added here one at a time, when each one is implemented, so the
 * project keeps compiling after every step.
 */
public interface FileStorageService {

    /**
     * Step 1 of the upload flow.
     * Checks the file, saves it in the database as PENDING_UPLOAD, and returns a
     * short-lived URL that the client uses to send the file bytes straight to S3.
     *
     * @param email   email of the logged-in user (the uploader)
     * @param request what the client says about the file (name, type, size, category)
     */
    PresignedUrlResponse startUpload(String email, UploadRequest request);

    /**
     * Step 3 of the upload flow (after the client sent the bytes to S3).
     * Checks with S3 that the file really arrived with the declared size and type,
     * then marks it READY.
     *
     * @param email  email of the logged-in user (must be the uploader)
     * @param fileId id returned by startUpload
     */
    FileResponse confirmUpload(String email, Long fileId);

    /**
     * Returns a short-lived link to download a READY file.
     * Does NOT check who may view the file: the calling module does that first.
     *
     * @param fileId id of the file to download
     */
    PresignedUrlResponse getDownloadUrl(Long fileId);

    /**
     * Deletes a file the user owns: from S3 and from the database.
     * Safe to call again if a previous attempt failed halfway.
     *
     * @param email  email of the logged-in user (must be the uploader)
     * @param fileId id of the file to delete
     */
    void delete(String email, Long fileId);
}
