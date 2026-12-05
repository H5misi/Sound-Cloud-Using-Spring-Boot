package com.soundcloud.SoundCloudUsingSpringBoot.file.dto;

import java.time.Instant;

/**
 * Response carrying a short-lived presigned S3 URL.
 *
 * Used for both directions:
 * - upload: the client PUTs the file bytes to "url", sending exactly the
 *   Content-Type it declared in UploadRequest (it is part of the signature).
 * - download: the client GETs the file from "url".
 */
public record PresignedUrlResponse(

        /**
         * ID of the StoredFile record; used later to confirm the upload
         * and to attach the file (e.g. as an avatar or a track).
         */
        Long fileId,

        // The presigned S3 URL.
        String url,

        /**
         * Moment the URL stops working.
         *
         * Instant (not LocalDateTime): serialized in UTC with a "Z" suffix,
         * so every client reads the same moment regardless of its time zone.
         */
        Instant expiresAt) {

}
