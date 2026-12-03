package com.soundcloud.SoundCloudUsingSpringBoot.common.util;

import java.util.Locale;
import java.util.Map;

import com.soundcloud.SoundCloudUsingSpringBoot.common.exception.BadRequestException;
import com.soundcloud.SoundCloudUsingSpringBoot.file.entity.FileType;

/**
 * Validation rules and helpers for uploaded files (audio and images).
 */
public final class FileUtil {

    /**
     * Maximum allowed size of an audio upload: 100 MB.
     *
     * long -> byte counts can exceed int's range (~2 GB); the L suffix makes
     * the multiplication itself run in long.
     */
    private static final long MAX_AUDIO_SIZE_BYTES = 100L * 1024 * 1024;

    /**
     * Maximum allowed size of an image upload: 5 MB.
     */
    private static final long MAX_IMAGE_SIZE_BYTES = 5L * 1024 * 1024;

    /**
     * Allowed audio MIME types mapped to the extension used in the S3 object key.
     *
     * One map answers both "is it allowed?" (containsKey) and "which extension?" (get).
     * Map.of -> immutable, so the rules cannot change at runtime.
     * Browsers report WAV as either audio/wav or audio/x-wav.
     */
    private static final Map<String, String> AUDIO_TYPES = Map.of(
            "audio/mpeg", "mp3",
            "audio/wav", "wav",
            "audio/x-wav", "wav");

    /**
     * Allowed image MIME types mapped to the extension used in the S3 object key.
     */
    private static final Map<String, String> IMAGE_TYPES = Map.of(
            "image/jpeg", "jpg",
            "image/png", "png",
            "image/webp", "webp");

    /**
     * Prevent instantiation of this utility class.
     */
    private FileUtil() {
    }

    /**
     * Ensures the content type is allowed for the given FileType and that the
     * size does not exceed that type's limit.
     *
     * @throws BadRequestException if the content type or size is not allowed
     */
    public static void validate(FileType fileType, String contentType, long size) {

        // Type first: without an allowed type there is no meaningful size limit.
        if (!allowedTypes(fileType).containsKey(normalize(contentType))) {
            throw new BadRequestException(
                    "Unsupported " + fileType.name().toLowerCase(Locale.ROOT)
                            + " content type: " + contentType);
        }

        if (size > maxSize(fileType)) {
            throw new BadRequestException(
                    "File exceeds the maximum allowed size of "
                            + maxSize(fileType) / (1024 * 1024) + " MB");
        }
    }

    /**
     * Returns the extension (without the dot) for an allowed content type.
     *
     * Throws instead of returning null so a missed validate() call can never
     * produce an object key like ".../uuid.null".
     *
     * @throws BadRequestException if the content type is not allowed for this FileType
     */
    public static String getExtension(FileType fileType, String contentType) {

        String extension = allowedTypes(fileType).get(normalize(contentType));

        if (extension == null) {
            throw new BadRequestException("Unsupported content type: " + contentType);
        }

        return extension;
    }

    /**
     * Switch expression over the enum must cover every constant: adding a new
     * FileType breaks compilation here until its rules are defined.
     */
    private static Map<String, String> allowedTypes(FileType fileType) {
        return switch (fileType) {
            case AUDIO -> AUDIO_TYPES;
            case IMAGE -> IMAGE_TYPES;
        };
    }

    private static long maxSize(FileType fileType) {
        return switch (fileType) {
            case AUDIO -> MAX_AUDIO_SIZE_BYTES;
            case IMAGE -> MAX_IMAGE_SIZE_BYTES;
        };
    }

    /**
     * MIME types are case-insensitive; trim and lowercase before lookup.
     * Locale.ROOT -> same result on every machine (e.g. Turkish locale lowercases "I" differently).
     * Null is rejected earlier by @NotBlank on the request DTO.
     */
    private static String normalize(String contentType) {
        return contentType.trim().toLowerCase(Locale.ROOT);
    }
}
