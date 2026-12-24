package com.soundcloud.SoundCloudUsingSpringBoot.file.controller;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.soundcloud.SoundCloudUsingSpringBoot.file.dto.FileResponse;
import com.soundcloud.SoundCloudUsingSpringBoot.file.dto.PresignedUrlResponse;
import com.soundcloud.SoundCloudUsingSpringBoot.file.dto.UploadRequest;
import com.soundcloud.SoundCloudUsingSpringBoot.file.service.FileStorageService;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;

/**
 * HTTP "front desk" for files: receives the request, passes it to the service,
 * and sends back the answer with the right status code. No business logic here;
 * all checks (type, size, owner, status, S3) live in FileStorageService.
 *
 * @RestController -> this class answers HTTP requests; return values become JSON.
 * @RequestMapping("/files") -> every address below starts with /files.
 * @RequiredArgsConstructor -> Lombok writes the constructor; Spring passes in the service.
 *
 * All endpoints require login: SecurityConfig's anyRequest().authenticated()
 * already covers /files, so `authentication` is never null here.
 *
 * getDownloadUrl is deliberately NOT exposed here (decision C3): only other
 * modules (Users, Tracks) call it, after their own "who may see this?" checks.
 */
@RestController
@RequestMapping("/files")
@RequiredArgsConstructor
public class FileController {

    // The interface, not the Impl: the controller only needs to know WHAT the service can do.
    private final FileStorageService fileStorageService;

    /**
     * POST /files -> step 1 of the upload: creates the file record (PENDING_UPLOAD)
     * and returns a 15-minute link to upload the bytes straight to S3.
     *
     * @Valid        -> runs UploadRequest's rules (@NotBlank, @Positive, ...);
     *                  a bad body becomes 400 with the list of wrong fields.
     * @RequestBody  -> reads the JSON body into an UploadRequest.
     * 201 Created   -> a new file record was created.
     */
    @PostMapping
    public ResponseEntity<PresignedUrlResponse> startUpload(
            @Valid @RequestBody UploadRequest request,
            Authentication authentication) {

        // getName() returns the logged-in user's email (same as UserController).
        PresignedUrlResponse response = fileStorageService.startUpload(authentication.getName(), request);

        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    /**
     * POST /files/{id}/confirm -> step 3 of the upload: the client says "the bytes
     * are in S3"; the service checks S3 and marks the file READY.
     *
     * @PathVariable -> reads {id} from the address, e.g. /files/42/confirm -> 42.
     *                  A non-number (e.g. /files/abc/confirm) becomes 400.
     * 200 OK        -> also on a retry (the service returns an already-READY file as-is).
     */
    @PostMapping("/{id}/confirm")
    public ResponseEntity<FileResponse> confirmUpload(
            @PathVariable Long id,
            Authentication authentication) {

        FileResponse response = fileStorageService.confirmUpload(authentication.getName(), id);

        return ResponseEntity.ok(response);
    }

    /**
     * DELETE /files/{id} -> removes the user's own file from S3 and the database.
     *
     * 204 No Content -> done, and there is nothing to send back
     *                   (ResponseEntity<Void>: the answer has no body).
     */
    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(
            @PathVariable Long id,
            Authentication authentication) {

        fileStorageService.delete(authentication.getName(), id);

        return ResponseEntity.noContent().build();
    }
}
