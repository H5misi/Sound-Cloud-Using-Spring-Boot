package com.soundcloud.SoundCloudUsingSpringBoot.file.dto;

import com.soundcloud.SoundCloudUsingSpringBoot.file.entity.FileType;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

/**
 * Request body used to start a file upload (presigned URL flow).
 *
 * The backend never receives the file bytes, so this record is the only
 * description of the file it gets before signing the upload URL.
 *
 * Presence/shape is validated here (@Valid in the controller);
 * whether the type and size are allowed is checked by FileUtil.
 */
public record UploadRequest(

        /**
         * File name on the user's device (e.g. "my song.mp3").
         * Kept for display only; the S3 object key uses a UUID instead.
         *
         * @Size(max = 255): matches the StoredFile.originalFilename column length,
         * so a longer name returns 400 instead of failing in the database (500).
         */
        @NotBlank
        @Size(max = 255)
        String originalFilename,

        /**
         * MIME type declared by the client (e.g. "audio/mpeg").
         *
         * @NotBlank only: whether the type is allowed is FileUtil's job.
         * It also guarantees FileUtil never receives null.
         */
        @NotBlank
        String contentType,

        /**
         * File size in bytes.
         *
         * Long (not long): a missing field stays null, so @NotNull reports
         * "must not be null" instead of the value silently becoming 0.
         * @Positive: FileUtil checks the upper limit; the lower limit is checked here.
         */
        @NotNull
        @Positive
        Long size,

        /**
         * Category of the file (AUDIO or IMAGE), declared by the client.
         *
         * Selects the FileUtil rules and the S3 key prefix, and is stored in
         * StoredFile. It is the category, not the purpose (avatar, cover, track):
         * consuming modules check the purpose.
         */
        @NotNull
        FileType fileType) {

}
