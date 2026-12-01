package com.ecofood.app.file.entity;

import com.ecofood.core.entity.BaseEntity;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.bson.types.ObjectId;
import org.springframework.data.mongodb.core.mapping.Document;
import org.springframework.data.mongodb.core.mapping.Field;

/**
 * Metadata for one image uploaded to the shared Azure Blob container. The
 * blob holds the bytes; this document's own Mongo id is handed out as
 * "fileId" (see FileStorageService.upload) and is what Tenant.logoUrl /
 * Product*.imageUrl now store, resolved back to the blob's public URL on
 * read via FileStorageService.resolveUrl().
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
@Document(collection = "file")
public class FileEntity extends BaseEntity {

  @Field("tenant_id")
  private ObjectId tenantId;

  /** Path inside the blob container, e.g. "{tenantId}/{uuid}.jpg". */
  @Field("blob_name")
  private String blobName;

  @Field("original_file_name")
  private String originalFileName;

  @Field("content_type")
  private String contentType;

  @Field("size_bytes")
  private long sizeBytes;
}
