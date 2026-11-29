package com.soundcloud.SoundCloudUsingSpringBoot.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

/**
 * Creates the AWS SDK objects used to work with Amazon S3.
 *
 * @Configuration -> marks this class as a source of bean definitions; each
 * @Bean method runs once and its result is kept as a singleton
 * (both clients are thread-safe and meant to be shared).
 */
@Configuration
public class S3Config {

    @Value("${aws.region}")
    private String region;

    @Value("${aws.access-key-id}")
    private String accessKeyId;

    @Value("${aws.secret-access-key}")
    private String secretAccessKey;

    /**
     * Builds credentials from the configured keys.
     *
     * StaticCredentialsProvider is used because the keys come from .env through
     * Spring's Environment, which the SDK's default provider chain (OS env vars,
     * ~/.aws/credentials, ...) cannot see.
     */
    private StaticCredentialsProvider credentialsProvider() {
        return StaticCredentialsProvider.create(
                AwsBasicCredentials.create(accessKeyId, secretAccessKey));
    }

    /**
     * Client that sends real requests to S3 (HeadObject on upload confirmation,
     * DeleteObject on file deletion).
     */
    @Bean
    public S3Client s3Client() {
        return S3Client.builder()
                .region(Region.of(region))
                .credentialsProvider(credentialsProvider())
                .build();
    }

    /**
     * Generates presigned PUT/GET URLs. It never calls AWS; it signs URLs
     * locally using the same region and credentials.
     */
    @Bean
    public S3Presigner s3Presigner() {
        return S3Presigner.builder()
                .region(Region.of(region))
                .credentialsProvider(credentialsProvider())
                .build();
    }
}
