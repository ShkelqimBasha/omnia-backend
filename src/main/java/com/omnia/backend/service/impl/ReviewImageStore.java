package com.omnia.backend.service.impl;

import com.omnia.backend.entity.Review;
import com.omnia.backend.entity.ReviewImage;
import com.omnia.backend.entity.UploadedFile;
import com.omnia.backend.repository.ReviewImageRepository;
import com.omnia.backend.service.interfaces.FileStorageService;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;

/**
 * Storage side of review photos. Files go through {@link FileStorageService}, the same
 * validation and upload directory as product photos; there is no second image pipeline.
 * Who may add or remove a photo is decided by {@link ReviewServiceImpl}.
 */
@Component
public class ReviewImageStore {

    private final ReviewImageRepository reviewImageRepository;
    private final FileStorageService fileStorageService;

    public ReviewImageStore(
            ReviewImageRepository reviewImageRepository,
            FileStorageService fileStorageService
    ) {
        this.reviewImageRepository = reviewImageRepository;
        this.fileStorageService = fileStorageService;
    }

    /** Validates and stores the file, then attaches it to the review as its last photo. */
    public ReviewImage add(Review review, MultipartFile file) {
        UploadedFile uploadedFile = fileStorageService.storeFile(file);

        ReviewImage image = reviewImageRepository.saveAndFlush(
                ReviewImage.builder()
                        .review(review)
                        .uploadedFile(uploadedFile)
                        .sortPosition(review.getImages().size())
                        .build()
        );

        review.getImages().add(image);
        return image;
    }

    /** Removes one photo of the review, closes the gap in the order and deletes its file. */
    public void remove(Review review, ReviewImage image) {
        Long fileId = image.getUploadedFile().getId();

        review.getImages().remove(image);
        for (int position = 0; position < review.getImages().size(); position++) {
            review.getImages().get(position).setSortPosition(position);
        }

        // The photo row must be gone before the file row it points to (ON DELETE RESTRICT).
        reviewImageRepository.delete(image);
        reviewImageRepository.flush();

        fileStorageService.deleteFile(fileId);
    }

    /**
     * Deletes the stored files of photos whose rows are already gone (their review was
     * deleted). Metadata row first, then the file on disk, as DELETE /api/files/{id} does.
     */
    public void deleteFiles(List<Long> fileIds) {
        reviewImageRepository.flush();
        fileIds.forEach(fileStorageService::deleteFile);
    }
}
