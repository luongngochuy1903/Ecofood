package com.ecofood.app.file.service;

import com.azure.storage.blob.BlobClient;
import com.azure.storage.blob.BlobContainerClient;
import com.azure.storage.blob.models.BlobHttpHeaders;
import com.ecofood.app.config.BadRequestException;
import com.ecofood.app.file.dto.FileUploadResponse;
import com.ecofood.app.file.entity.FileEntity;
import com.ecofood.app.file.repository.FileRepository;
import com.ecofood.core.security.AuthenticationContext;
import java.io.InputStream;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.bson.types.ObjectId;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * Uploads images to the shared, public-read Azure Blob container and keeps
 * one FileEntity row per upload so the entity's own Mongo id can later be
 * handed out as a short "fileId" and resolved back to the blob's URL.
 *
 * Tenant.logoUrl / Product*.imageUrl are repurposed to hold that fileId
 * going forward instead of a raw URL (see ProductValidation and
 * ProductProcessWriteServiceImpl, which now accept either shape). resolveUrl()
 * is what keeps existing documents that still hold a pre-upload raw URL
 * working unchanged: anything that isn't a 24-char hex ObjectId is assumed
 * to already be a real URL and is passed through as-is.
 */
@Service
@RequiredArgsConstructor
public class FileStorageService {

  private static final Set<String> ALLOWED_CONTENT_TYPES =
      Set.of("image/jpeg", "image/png", "image/webp", "image/gif");

  private final FileRepository fileRepository;
  private final BlobContainerClient blobContainerClient;

  @Value("${app.storage.azure.max-file-size-bytes:5242880}")
  private long maxFileSizeBytes;

  public FileUploadResponse upload(String originalFileName, String contentType, long sizeBytes, InputStream content) {
    if (contentType == null || !ALLOWED_CONTENT_TYPES.contains(contentType.toLowerCase())) {
      throw new BadRequestException("Only JPEG, PNG, WEBP or GIF images are allowed");
    }
    if (sizeBytes <= 0 || sizeBytes > maxFileSizeBytes) {
      throw new BadRequestException("Image must be between 1 byte and " + (maxFileSizeBytes / (1024 * 1024)) + "MB");
    }

    ObjectId tenantId = AuthenticationContext.getTenantId();
    String blobName = tenantId.toHexString() + "/" + UUID.randomUUID() + extensionFor(contentType);

    BlobClient blobClient = blobContainerClient.getBlobClient(blobName);
    blobClient.upload(content, sizeBytes, true);
    blobClient.setHttpHeaders(new BlobHttpHeaders().setContentType(contentType));

    FileEntity saved = fileRepository.save(FileEntity.builder()
        .tenantId(tenantId)
        .blobName(blobName)
        .originalFileName(originalFileName)
        .contentType(contentType)
        .sizeBytes(sizeBytes)
        .build());

    return new FileUploadResponse(saved.getIdAsString(), blobClient.getBlobUrl());
  }

  /**
   * fileId -> public blob URL. Returns the input unchanged if it's null/blank
   * or not a well-formed ObjectId (treated as a legacy raw URL), and also
   * unchanged (rather than null) if it IS a well-formed fileId but no
   * matching row exists (e.g. its FileEntity was deleted) — callers display
   * a dead reference rather than silently losing the field.
   */
  public String resolveUrl(String fileIdOrUrl) {
    if (fileIdOrUrl == null || fileIdOrUrl.isBlank() || !ObjectId.isValid(fileIdOrUrl)) {
      return fileIdOrUrl;
    }
    return fileRepository.findById(new ObjectId(fileIdOrUrl))
        .map(f -> blobContainerClient.getBlobClient(f.getBlobName()).getBlobUrl())
        .orElse(fileIdOrUrl);
  }

  private String extensionFor(String contentType) {
    return switch (contentType.toLowerCase()) {
      case "image/jpeg" -> ".jpg";
      case "image/png" -> ".png";
      case "image/webp" -> ".webp";
      case "image/gif" -> ".gif";
      default -> "";
    };
  }
}
