SET NAMES utf8mb4;

/*
 * Photos on reviews: a buyer attaches up to 3 photos to their own review
 * (POST /api/reviews/{reviewId}/images). The limit of 3 is enforced by the service.
 *
 * review_id:        deleting the review deletes its photo rows.
 * uploaded_file_id: the stored file, the same way product_images points to it: one file
 *                   belongs to one photo, and the file row cannot be deleted while a photo
 *                   still uses it.
 * position:         order of the photos inside the review, 0..n-1.
 */

CREATE TABLE review_images (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    review_id BIGINT NOT NULL,
    uploaded_file_id BIGINT NOT NULL,
    position INT NOT NULL DEFAULT 0,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    CONSTRAINT fk_review_images_review
        FOREIGN KEY (review_id) REFERENCES reviews (id) ON DELETE CASCADE,
    CONSTRAINT fk_review_images_uploaded_file
        FOREIGN KEY (uploaded_file_id) REFERENCES uploaded_files (id) ON DELETE RESTRICT,
    CONSTRAINT uk_review_images_uploaded_file UNIQUE (uploaded_file_id),
    INDEX idx_review_images_review (review_id, position)
);
