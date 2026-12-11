package com.omnia.backend.repository;

import com.omnia.backend.entity.ReviewImage;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ReviewImageRepository extends JpaRepository<ReviewImage, Long> {

    /** The file is a photo of a review that is not hidden, on an ACTIVE product. */
    @Query("""
            select case when count(image) > 0
                        then true
                        else false
                   end
            from ReviewImage image
            where image.uploadedFile.id = :uploadedFileId
              and image.review.hidden = false
              and image.review.product.status = com.omnia.backend.enums.ProductStatus.ACTIVE
            """)
    boolean existsForVisibleReviewByUploadedFileId(
            @Param("uploadedFileId") Long uploadedFileId
    );
}
