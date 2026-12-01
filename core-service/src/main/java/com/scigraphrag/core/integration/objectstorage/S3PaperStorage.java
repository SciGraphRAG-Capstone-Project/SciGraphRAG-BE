package com.scigraphrag.core.integration.objectstorage;

import com.scigraphrag.core.modules.paper.service.port.PaperStoragePort;
import java.io.InputStream;
import java.net.URI;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3Configuration;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;

@Configuration(proxyBeanMethods = false)
class S3PaperStorageConfiguration {
    @Bean
    S3Client paperS3Client(
            @Value("${core.paper.storage.region}") String region,
            @Value("${core.paper.storage.endpoint}") String endpoint) {
        var builder =
                S3Client.builder()
                        .region(Region.of(region))
                        .credentialsProvider(DefaultCredentialsProvider.create())
                        .serviceConfiguration(
                                S3Configuration.builder()
                                        .pathStyleAccessEnabled(!endpoint.isBlank())
                                        .build());
        if (!endpoint.isBlank()) {
            builder.endpointOverride(URI.create(endpoint));
        }
        return builder.build();
    }

    @Bean
    PaperStoragePort paperStoragePort(
            S3Client client, @Value("${core.paper.storage.bucket}") String bucket) {
        return new S3PaperStorage(client, bucket);
    }
}

final class S3PaperStorage implements PaperStoragePort {
    private final S3Client client;
    private final String bucket;

    S3PaperStorage(S3Client client, String bucket) {
        this.client = client;
        this.bucket = bucket;
    }

    @Override
    public void write(String objectKey, InputStream content, long sizeBytes, String contentType) {
        client.putObject(
                PutObjectRequest.builder()
                        .bucket(bucket)
                        .key(objectKey)
                        .contentType(contentType)
                        .build(),
                RequestBody.fromInputStream(content, sizeBytes));
    }

    @Override
    public InputStream read(String objectKey) {
        return client.getObject(GetObjectRequest.builder().bucket(bucket).key(objectKey).build());
    }

    @Override
    public void delete(String objectKey) {
        client.deleteObject(DeleteObjectRequest.builder().bucket(bucket).key(objectKey).build());
    }
}
