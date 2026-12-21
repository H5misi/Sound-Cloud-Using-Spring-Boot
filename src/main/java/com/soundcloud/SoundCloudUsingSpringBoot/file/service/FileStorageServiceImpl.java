package com.soundcloud.SoundCloudUsingSpringBoot.file.service;

import java.time.Duration;
import java.util.Locale;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.soundcloud.SoundCloudUsingSpringBoot.common.exception.AccessDeniedException;
import com.soundcloud.SoundCloudUsingSpringBoot.common.exception.BadRequestException;
import com.soundcloud.SoundCloudUsingSpringBoot.common.exception.ResourceNotFoundException;
import com.soundcloud.SoundCloudUsingSpringBoot.common.util.FileUtil;
import com.soundcloud.SoundCloudUsingSpringBoot.file.dto.FileResponse;
import com.soundcloud.SoundCloudUsingSpringBoot.file.dto.PresignedUrlResponse;
import com.soundcloud.SoundCloudUsingSpringBoot.file.dto.UploadRequest;
import com.soundcloud.SoundCloudUsingSpringBoot.file.entity.FileStatus;
import com.soundcloud.SoundCloudUsingSpringBoot.file.entity.FileType;
import com.soundcloud.SoundCloudUsingSpringBoot.file.entity.StoredFile;
import com.soundcloud.SoundCloudUsingSpringBoot.file.repository.StoredFileRepository;
import com.soundcloud.SoundCloudUsingSpringBoot.user.entity.User;
import com.soundcloud.SoundCloudUsingSpringBoot.user.repository.UserRepository;

import lombok.RequiredArgsConstructor;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectResponse;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import software.amazon.awssdk.services.s3.presigner.model.GetObjectPresignRequest;
import software.amazon.awssdk.services.s3.presigner.model.PresignedGetObjectRequest;
import software.amazon.awssdk.services.s3.presigner.model.PresignedPutObjectRequest;
import software.amazon.awssdk.services.s3.presigner.model.PutObjectPresignRequest;

/**
 * @Service -> Spring creates ONE object of this class when the app starts, and
 *          gives it to any class that asks for a FileStorageService.
 *
 * @RequiredArgsConstructor -> Lombok writes a constructor that takes every
 *          "final" field. Spring calls that constructor and passes in the beans
 *          (constructor injection), so we don't write it ourselves.
 */
@Service
@RequiredArgsConstructor
public class FileStorageServiceImpl implements FileStorageService {

    // Saves / finds / deletes StoredFile rows in the database.
    private final StoredFileRepository storedFileRepository;

    // Loads the User entity: we need it for StoredFile.uploadedBy and its id for the S3 key.
    private final UserRepository userRepository;

    // Sends real requests to S3 over the network (HeadObject in confirm; DeleteObject later in delete).
    private final S3Client s3Client;

    // Creates signed URLs. Signing is done on our machine; it does NOT contact AWS.
    private final S3Presigner s3Presigner;

    /**
     * Settings read from application.properties.
     * They are NOT final, because Lombok's constructor only covers final fields;
     * Spring fills @Value fields after the object is created (same as AuthServiceImpl).
     */
    @Value("${aws.s3.bucket}")
    private String bucket;

    @Value("${aws.s3.presigned-url-expiration-minutes}")
    private long urlExpirationMinutes;


    /**
     * Finds the user by email, or throws ResourceNotFoundException (404).
     * A helper because confirm and delete will need the same lookup.
     */
    private User findUserByEmail(String email){
        return userRepository.findByEmail(email).orElseThrow(() -> new ResourceNotFoundException("User", email));
    }

    /**
     * Finds the file row by id, or throws ResourceNotFoundException (404).
     * findById returns an Optional (a box that holds the file or is empty);
     * orElseThrow gives the file, or throws the error if the box is empty.
     */
    private StoredFile findFileById(Long fileId) {
        return storedFileRepository.findById(fileId)
                .orElseThrow(() -> new ResourceNotFoundException("File", fileId));
    }

    /**
     * Throws AccessDeniedException (403) if the file was uploaded by another user.
     *
     * - getUploadedBy() is LAZY: Hibernate puts a placeholder (proxy) there that
     *   already knows the user's id, so getId() does not run an extra query.
     * - Ids are Long objects, so they are compared with equals() (same value),
     *   not == (same object in memory).
     */
    private void checkOwnership(StoredFile file, User user) {
        if (!file.getUploadedBy().getId().equals(user.getId())) {
            throw new AccessDeniedException("You do not have permission to modify this file");
        }
    }

    /**
     * Copies the safe-to-show fields of the entity into the response record.
     * The entity itself is not returned: it holds the S3 objectKey and the full
     * uploadedBy user, which the client must not see.
     * Values are passed in the same order as the FileResponse record lists them.
     */
    private FileResponse toFileResponse(StoredFile file) {
        return new FileResponse(
                file.getId(),
                file.getOriginalFilename(),
                file.getContentType(),
                file.getFileType(),
                file.getSize(),
                file.getFileStatus(),
                file.getCreatedAt());
    }

    /**
     * Builds the S3 object key (the file's "path" inside the bucket):
     *   {audio|image}/{userId}/{UUID}.{ext}   e.g. audio/7/3f2a...c1.mp3
     *
     * - fileType in lower case: groups audio and images under separate folders.
     *   Locale.ROOT makes toLowerCase give the same result on every machine.
     * - userId: groups each user's files together.
     * - UUID: a random unique name, so two files never get the same key, and the
     *   user's own filename (which may contain strange characters) is never used.
     * - extension: taken from the validated content type, not from the filename.
     */
    private  String buildObjectKey(FileType fileType, Long userId, String contentType){
        String extension = FileUtil.getExtension(fileType, contentType);
        return fileType.name().toLowerCase(Locale.ROOT)
                + "/" + userId
                + "/" + UUID.randomUUID()
                + "." + extension;
    }

    /**
     * @Transactional -> all database work in this method succeeds or is undone
     *          together. If anything throws after save() (for example signing the
     *          URL), the saved row is removed again, so we never keep a row that
     *          the client got no upload URL for.
     */
    @Override
    @Transactional
    public PresignedUrlResponse startUpload(String email, UploadRequest request){

        // 1. Is this file allowed? (type + size). Done first because it costs
        //    nothing: bad input is rejected before touching the database.
        //    Throws BadRequestException (400) if not allowed.
        FileUtil.validate(request.fileType(), request.contentType(), request.size());

        // 2. Who is uploading?
        User user = findUserByEmail(email);

        // 3. Where will the file live in S3?
        String objectKey = buildObjectKey(request.fileType(), user.getId(), request.contentType());


        // 4. Record the file in the database, waiting for its bytes (PENDING_UPLOAD).
        //    contentType is stored exactly as the client sent it: the same value is
        //    signed below, and the client must send that same value when uploading.
        StoredFile file = new StoredFile();

        file.setObjectKey(objectKey);
        file.setOriginalFilename(request.originalFilename());
        file.setContentType(request.contentType());
        file.setFileType(request.fileType());
        file.setSize(request.size());
        file.setUploadedBy(user);
        file.setFileStatus(FileStatus.PENDING_UPLOAD);

        // save() returns the saved entity, which now has its generated id.
        // That id is what the client sends back later to confirm the upload.
        StoredFile savedFile = storedFileRepository.save(file);


        // 5. Create the upload URL.
        // 5a. Describes the upload we're allowing: which bucket, which key, which
        //     type and which size. Because type and size are part of the signature,
        //     S3 itself rejects an upload with a different type or size.
        PutObjectRequest putObjectRequest = PutObjectRequest.builder()
                .bucket(bucket)
                .key(objectKey)
                .contentType(request.contentType())
                .contentLength(request.size())
                .build();

        // 5b. Wraps the upload with how long the URL stays valid (15 minutes).
        PutObjectPresignRequest presignRequest = PutObjectPresignRequest.builder()
                .signatureDuration(Duration.ofMinutes(urlExpirationMinutes))
                .putObjectRequest(putObjectRequest)
                .build();

        // 5c. Signs it. The result holds the URL and its exact expiry time.
        PresignedPutObjectRequest presigned = s3Presigner.presignPutObject(presignRequest);

        // 6. Answer the client.
        //    url() returns a java.net.URL, so toString() turns it into plain text.
        //    expiration() is the exact expiry time written into the signature.
        return new PresignedUrlResponse(
                savedFile.getId(),
                presigned.url().toString(),
                presigned.expiration());
    }

    /**
     * @Transactional -> the status change is saved at the end, or not at all if
     *          an error is thrown.
     */
    @Override
    @Transactional
    public FileResponse confirmUpload(String email, Long fileId) {

        // 1-3. Who is asking, which file, and is it theirs?
        User user = findUserByEmail(email);
        StoredFile file = findFileById(fileId);
        checkOwnership(file, user);

        // 4. Already confirmed earlier: return it again without asking S3.
        //    This makes a retry safe (e.g. the client lost our first answer).
        //    Enum values are single fixed objects, so == is correct here.
        if (file.getFileStatus() == FileStatus.READY) {
            return toFileResponse(file);
        }

        // Only a file that is waiting for its bytes can be confirmed
        // (e.g. a PENDING_DELETION file cannot).
        if (file.getFileStatus() != FileStatus.PENDING_UPLOAD) {
            throw new BadRequestException("File cannot be confirmed in its current state");
        }

        // 5. Ask S3 whether the file really arrived (HeadObject = the file's
        //    details only, without downloading its bytes).
        HeadObjectRequest headRequest = HeadObjectRequest.builder()
                .bucket(bucket)
                .key(file.getObjectKey())
                .build();

        // Declared before "try" because a variable created inside the try block
        // would not exist after it, and step 6 needs it.
        HeadObjectResponse head;
        try {
            head = s3Client.headObject(headRequest);
        } catch (NoSuchKeyException e) {
            // Not in S3: the client hasn't uploaded yet (or the upload failed).
            // The row stays PENDING_UPLOAD, so the client can upload again and retry.
            // Any other S3 error (wrong keys, no network) is not caught: it becomes
            // a 500, because it's our problem, not the client's.
            throw new BadRequestException("File has not been uploaded");
        }

        // 6. Second safety check: S3's size and type must match what was declared.
        //    (The upload URL already forces both, so this should never fail.)
        //    Long and String are objects, so they are compared with equals().
        if (!file.getSize().equals(head.contentLength())
                || !file.getContentType().equals(head.contentType())) {
            throw new BadRequestException("Uploaded file does not match the declared size or type");
        }

        // 7. Everything checks out: the file can now be used.
        file.setFileStatus(FileStatus.READY);
        StoredFile savedFile = storedFileRepository.save(file);

        return toFileResponse(savedFile);
    }

    /**
     * @Transactional(readOnly = true) -> only reads from the database, nothing
     *          is changed, so the database can skip preparing for changes.
     *
     * No "who is asking?" check here (decision S2): the calling module (e.g. Tracks
     * for a private track) decides who may view the file before asking for a link.
     */
    @Override
    @Transactional(readOnly = true)
    public PresignedUrlResponse getDownloadUrl(Long fileId) {

        // 1. Does the file exist?
        StoredFile file = findFileById(fileId);

        // 2. Only READY files can be downloaded (not waiting for bytes, not being deleted).
        if (file.getFileStatus() != FileStatus.READY) {
            throw new BadRequestException("File is not available for download");
        }

        // 3. Sign a download link: which file, and for how long.
        //    Same three pieces as the upload link in startUpload, with Get instead
        //    of Put. No type or size here: the client only reads.
        GetObjectRequest getObjectRequest = GetObjectRequest.builder()
                .bucket(bucket)
                .key(file.getObjectKey())
                .build();

        GetObjectPresignRequest presignRequest = GetObjectPresignRequest.builder()
                .signatureDuration(Duration.ofMinutes(urlExpirationMinutes))
                .getObjectRequest(getObjectRequest)
                .build();

        // Signed on our machine; does NOT contact AWS.
        PresignedGetObjectRequest presigned = s3Presigner.presignGetObject(presignRequest);

        // 4. Same answer shape as startUpload (one record for both directions, D7).
        return new PresignedUrlResponse(
                file.getId(),
                presigned.url().toString(),
                presigned.expiration());
    }

    /**
     * NO @Transactional on purpose (decision S12) - do not add it:
     * each repository call (save, delete) commits on its own, right away.
     * So the PENDING_DELETION mark is permanent BEFORE we call S3. If S3 fails,
     * the mark stays, the file can't be downloaded, and delete can be called again.
     * With one transaction, an S3 failure would undo the mark too.
     */
    @Override
    public void delete(String email, Long fileId) {

        // 1-3. Who is asking, which file, and is it theirs?
        User user = findUserByEmail(email);
        StoredFile file = findFileById(fileId);
        checkOwnership(file, user);

        // 4. Leave a permanent note: "this file is being deleted".
        //    Skipped on a retry, when the note is already there.
        //    Any status can be deleted, including PENDING_UPLOAD (a cancelled upload).
        if (file.getFileStatus() != FileStatus.PENDING_DELETION) {
            file.setFileStatus(FileStatus.PENDING_DELETION);
            file = storedFileRepository.save(file);
        }

        // 5. Remove the bytes from S3 (a real network call to AWS).
        //    If this throws, the row stays PENDING_DELETION (500 to the client),
        //    and calling delete again finishes the job. Deleting a file that is
        //    already gone from S3 still counts as a success.
        DeleteObjectRequest deleteRequest = DeleteObjectRequest.builder()
                .bucket(bucket)
                .key(file.getObjectKey())
                .build();

        s3Client.deleteObject(deleteRequest);

        // 6. S3 is clean, so the row can go too.
        storedFileRepository.delete(file);
    }
}
