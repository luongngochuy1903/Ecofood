package com.ecofood.app.file.repository;

import com.ecofood.app.file.entity.FileEntity;
import org.bson.types.ObjectId;
import org.springframework.data.mongodb.repository.MongoRepository;

public interface FileRepository extends MongoRepository<FileEntity, ObjectId> {
}
