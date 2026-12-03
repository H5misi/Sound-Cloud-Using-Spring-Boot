package com.soundcloud.SoundCloudUsingSpringBoot.common.util;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

import com.soundcloud.SoundCloudUsingSpringBoot.common.exception.BadRequestException;
import com.soundcloud.SoundCloudUsingSpringBoot.file.entity.FileType;

class FileUtilTest {

    private static final long MB = 1024 * 1024;

    @Test
    void shouldAcceptValidAudioAndImage() {
        assertAll(
                () -> assertDoesNotThrow(() -> FileUtil.validate(FileType.AUDIO, "audio/mpeg", 10 * MB)),
                () -> assertDoesNotThrow(() -> FileUtil.validate(FileType.IMAGE, "image/png", 1 * MB)));
    }

    @Test
    void shouldRejectContentTypeNotAllowedForFileType() {
        // An image MIME type declared as AUDIO must be rejected.
        BadRequestException exception = assertThrows(BadRequestException.class,
                () -> FileUtil.validate(FileType.AUDIO, "image/png", 1 * MB));

        assertTrue(exception.getMessage().contains("Unsupported audio content type"));
    }

    @Test
    void shouldAcceptSizeExactlyAtLimitAndRejectOneByteOver() {
        assertAll(
                () -> assertDoesNotThrow(() -> FileUtil.validate(FileType.AUDIO, "audio/mpeg", 100 * MB)),
                () -> assertThrows(BadRequestException.class,
                        () -> FileUtil.validate(FileType.AUDIO, "audio/mpeg", 100 * MB + 1)),
                () -> assertDoesNotThrow(() -> FileUtil.validate(FileType.IMAGE, "image/jpeg", 5 * MB)),
                () -> assertThrows(BadRequestException.class,
                        () -> FileUtil.validate(FileType.IMAGE, "image/jpeg", 5 * MB + 1)));
    }

    @Test
    void shouldIgnoreCaseAndSurroundingSpacesInContentType() {
        assertAll(
                () -> assertDoesNotThrow(() -> FileUtil.validate(FileType.AUDIO, "Audio/MPEG", 1 * MB)),
                () -> assertEquals("mp3", FileUtil.getExtension(FileType.AUDIO, "  AUDIO/mpeg  ")));
    }

    @Test
    void shouldMapContentTypesToExtensions() {
        assertAll(
                () -> assertEquals("mp3", FileUtil.getExtension(FileType.AUDIO, "audio/mpeg")),
                () -> assertEquals("wav", FileUtil.getExtension(FileType.AUDIO, "audio/wav")),
                () -> assertEquals("wav", FileUtil.getExtension(FileType.AUDIO, "audio/x-wav")),
                () -> assertEquals("jpg", FileUtil.getExtension(FileType.IMAGE, "image/jpeg")),
                () -> assertEquals("png", FileUtil.getExtension(FileType.IMAGE, "image/png")),
                () -> assertEquals("webp", FileUtil.getExtension(FileType.IMAGE, "image/webp")));
    }

    @Test
    void getExtensionShouldThrowForUnsupportedContentType() {
        assertThrows(BadRequestException.class,
                () -> FileUtil.getExtension(FileType.IMAGE, "audio/mpeg"));
    }
}
