package com.ecofood.app.file.controller;

import com.ecofood.app.config.BadRequestException;
import com.ecofood.app.config.ForbiddenException;
import com.ecofood.app.file.dto.FileUploadResponse;
import com.ecofood.app.file.service.FileStorageService;
import com.ecofood.core.entity.RoleLevel;
import com.ecofood.core.service.ACLService;
import java.io.IOException;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

/**
 * Generic image-upload endpoint shared by tenant onboarding (logo) and
 * product definition (product image) — both store the returned fileId back
 * onto their existing logoUrl/imageUrl string field instead of a raw URL.
 * Tenant staff only (never a Customer),
 * and the upload is scoped to their own tenant (FileStorageService.upload reads the
 * tenant id off the caller's own token, same as every other tenant-scoped
 * write in this codebase).
 */
@RestController
@RequestMapping("/api/v1/files")
@RequiredArgsConstructor
public class FileController {

  private final FileStorageService fileStorageService;
  private final ACLService aclService;

  @ResponseStatus(HttpStatus.CREATED)
  @PostMapping(consumes = "multipart/form-data")
  public ResponseEntity<FileUploadResponse> upload(@RequestParam("file") MultipartFile file) {
    RoleLevel level = aclService.getMaxLevel();
    if (level == RoleLevel.CUSTOMER || level == RoleLevel.NONE) {
      throw new ForbiddenException("Only tenant staff may upload files");
    }
    if (file == null || file.isEmpty()) throw new BadRequestException("File is required");
    try {
      var result = fileStorageService.upload(
          file.getOriginalFilename(), file.getContentType(), file.getSize(), file.getInputStream());
      return ResponseEntity.status(HttpStatus.CREATED).body(result);
    } catch (IOException e) {
      throw new BadRequestException("Unable to read uploaded file: " + e.getMessage());
    }
  }
}
