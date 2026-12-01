package com.ecofood.app.config;

import com.azure.storage.blob.BlobContainerClient;
import com.azure.storage.blob.BlobContainerClientBuilder;
import com.azure.storage.blob.models.PublicAccessType;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Single blob container shared by every tenant's uploaded images (logo,
 * product photos) — blobs are namespaced by tenant id, not split across
 * per-tenant containers (see FileStorageService.upload). Public-read access
 * is intentional: it lets resolveUrl() hand back a directly-browsable blob
 * URL with no SAS token to mint, store or refresh.
 */
@Configuration
public class AzureBlobConfig {

  @Value("${app.storage.azure.connection-string}")
  private String connectionString;

  @Value("${app.storage.azure.container-name}")
  private String containerName;

  @Bean
  public BlobContainerClient blobContainerClient() {
    BlobContainerClient client = new BlobContainerClientBuilder()
        .connectionString(connectionString)
        .containerName(containerName)
        .buildClient();
    client.createIfNotExists();
    client.setAccessPolicy(PublicAccessType.BLOB, null);
    return client;
  }
}
