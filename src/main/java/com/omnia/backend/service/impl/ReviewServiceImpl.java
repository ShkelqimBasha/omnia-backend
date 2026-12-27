package com.omnia.backend.service.impl;

import com.omnia.backend.common.exception.ResourceAlreadyExistsException;
import com.omnia.backend.common.exception.ResourceNotFoundException;
import com.omnia.backend.dto.request.ReviewRequest;
import com.omnia.backend.dto.response.ReviewResponse;
import com.omnia.backend.entity.Product;
import com.omnia.backend.entity.Review;
import com.omnia.backend.entity.User;
import com.omnia.backend.mapper.ReviewMapper;
import com.omnia.backend.repository.ProductRepository;
import com.omnia.backend.repository.ReviewRepository;
import com.omnia.backend.repository.UserRepository;
import com.omnia.backend.service.interfaces.ReviewService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Service
public class ReviewServiceImpl implements ReviewService {

    private final ReviewRepository reviewRepository;
    private final ProductRepository productRepository;
    private final UserRepository userRepository;

    public ReviewServiceImpl(
            ReviewRepository reviewRepository,
            ProductRepository productRepository,
            UserRepository userRepository
    ) {
        this.reviewRepository = reviewRepository;
        this.productRepository = productRepository;
        this.userRepository = userRepository;
    }

    /* Review photos and their stored files. */
    private ReviewImageStore reviewImageStore;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setReviewImageStore(ReviewImageStore reviewImageStore) {
        this.reviewImageStore = reviewImageStore;
    }

    @Override
    @Transactional
    public ReviewResponse createReview(Long productId, ReviewRequest request) {

        User user = getCurrentUser();

        Product product = productRepository.findById(productId)
                .orElseThrow(() -> new ResourceNotFoundException("Product not found"));

        if (reviewRepository.existsByUserIdAndProductId(user.getId(), productId)) {
            throw new ResourceAlreadyExistsException("You have already reviewed this product");
        }

        // Only buyers who received the product can review it.
        if (!reviewRepository.hasDeliveredPurchase(user.getId(), productId)) {
            throw new org.springframework.security.access.AccessDeniedException(
                    "Only buyers with a delivered order of this product can review it");
        }

        Review review = Review.builder()
                .user(user)
                .product(product)
                .rating(request.getRating())
                .comment(request.getComment())
                .verifiedPurchase(true)
                .build();

        Review saved = reviewRepository.save(review);

        return ReviewMapper.toResponse(saved);
    }

    @Override
    @Transactional(readOnly = true)
    public List<ReviewResponse> getProductReviews(Long productId) {

        if (!productRepository.existsById(productId)) {
            throw new ResourceNotFoundException("Product not found");
        }

        return reviewRepository.findByProductId(productId)
                .stream()
                .filter(review -> !review.isHidden())
                .map(ReviewMapper::toResponse)
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public ReviewEligibility getEligibility(Long productId) {
        if (!productRepository.existsById(productId)) {
            throw new ResourceNotFoundException("Product not found");
        }
        User user = getCurrentUser();
        boolean reviewed = reviewRepository.existsByUserIdAndProductId(user.getId(), productId);
        boolean delivered = reviewRepository.hasDeliveredPurchase(user.getId(), productId);
        return new ReviewEligibility(delivered && !reviewed, delivered, reviewed);
    }

    @Override
    @Transactional(readOnly = true)
    public List<ReviewResponse> getMyReviews() {

        User user = getCurrentUser();

        return reviewRepository.findByUserId(user.getId())
                .stream()
                .map(ReviewMapper::toResponse)
                .toList();
    }

    @Override
    @Transactional
    public ReviewResponse updateReview(Long reviewId, ReviewRequest request) {

        User user = getCurrentUser();

        Review review = reviewRepository.findById(reviewId)
                .orElseThrow(() -> new ResourceNotFoundException("Review not found"));

        if (!review.getUser().getId().equals(user.getId())) {
            throw new org.springframework.security.access.AccessDeniedException("You are not allowed to update this review");
        }

        review.setRating(request.getRating());
        review.setComment(request.getComment());

        Review updated = reviewRepository.save(review);

        return ReviewMapper.toResponse(updated);
    }

    @Override
    @Transactional
    public void deleteReview(Long reviewId) {

        User user = getCurrentUser();

        Review review = reviewRepository.findById(reviewId)
                .orElseThrow(() -> new ResourceNotFoundException("Review not found"));

        if (!review.getUser().getId().equals(user.getId())) {
            throw new org.springframework.security.access.AccessDeniedException("You are not allowed to delete this review");
        }

        deleteWithPhotos(review);
    }

    @Override
    @Transactional
    public ReviewResponse addReviewImage(Long reviewId, org.springframework.web.multipart.MultipartFile file) {

        User user = getCurrentUser();

        // Locked, so two uploads at once cannot both pass the limit.
        Review review = findForModeration(reviewId);

        if (!review.getUser().getId().equals(user.getId())) {
            throw new org.springframework.security.access.AccessDeniedException(
                    "Only the author can add photos to this review");
        }

        if (review.getImages().size() >= MAX_REVIEW_IMAGES) {
            throw new IllegalArgumentException(
                    "Të shumtën " + MAX_REVIEW_IMAGES + " foto për një vlerësim");
        }

        reviewImageStore.add(review, file);

        return ReviewMapper.toResponse(review);
    }

    @Override
    @Transactional
    public ReviewResponse deleteReviewImage(Long reviewId, Long imageId) {

        User user = getCurrentUser();

        Review review = findForModeration(reviewId);

        if (!review.getUser().getId().equals(user.getId()) && !isSuperAdmin()) {
            throw new org.springframework.security.access.AccessDeniedException(
                    "You are not allowed to delete photos of this review");
        }

        com.omnia.backend.entity.ReviewImage image = review.getImages()
                .stream()
                .filter(candidate -> candidate.getId() != null && candidate.getId().equals(imageId))
                .findFirst()
                .orElseThrow(() -> new ResourceNotFoundException("Review photo not found"));

        reviewImageStore.remove(review, image);

        return ReviewMapper.toResponse(review);
    }

    /* Deletes the review, its photo rows and then the stored files of those photos. */
    private void deleteWithPhotos(Review review) {

        List<Long> fileIds = review.getImages() == null
                ? List.of()
                : review.getImages()
                .stream()
                .filter(image -> image.getUploadedFile() != null)
                .map(image -> image.getUploadedFile().getId())
                .toList();

        reviewRepository.delete(review);

        if (!fileIds.isEmpty()) {
            reviewImageStore.deleteFiles(fileIds);
        }
    }
    @Override
    @Transactional(readOnly = true)
    public List<ReviewResponse> getAllReviewsForAdmin() {

        return reviewRepository
                .findAllByOrderByCreatedAtDesc()
                .stream()
                .map(ReviewMapper::toResponse)
                .toList();
    }

    @Override
    @Transactional
    public void deleteReviewForAdmin(Long reviewId) {

        Review review = reviewRepository.findById(reviewId)
                .orElseThrow(
                        () -> new ResourceNotFoundException(
                                "Review not found"
                        )
                );

        deleteWithPhotos(review);
    }

    @Override
    @Transactional
    @org.springframework.security.access.prepost.PreAuthorize("hasRole('SUPER_ADMIN')")
    public ReviewResponse setReviewVisibility(Long reviewId, boolean hidden) {
        requireSuperAdmin();
        Review review = findForModeration(reviewId);
        review.setHidden(hidden);
        return ReviewMapper.toResponse(reviewRepository.save(review));
    }

    @Override
    @Transactional
    @org.springframework.security.access.prepost.PreAuthorize("hasRole('SUPER_ADMIN')")
    public ReviewResponse replyToReview(Long reviewId, String reply) {
        User admin = requireSuperAdmin();
        if (reply == null || reply.isBlank() || reply.trim().length() > 2000) {
            throw new IllegalArgumentException("Reply must contain between 1 and 2000 characters");
        }
        Review review = findForModeration(reviewId);
        review.setAdminReply(reply.trim());
        review.setRepliedBy(admin.getUsername());
        review.setRepliedAt(java.time.LocalDateTime.now());
        return ReviewMapper.toResponse(reviewRepository.save(review));
    }

    @Override
    @Transactional
    @org.springframework.security.access.prepost.PreAuthorize("hasRole('SUPER_ADMIN')")
    public ReviewResponse removeReviewReply(Long reviewId) {
        requireSuperAdmin();
        Review review = findForModeration(reviewId);
        review.setAdminReply(null);
        review.setRepliedBy(null);
        review.setRepliedAt(null);
        return ReviewMapper.toResponse(reviewRepository.save(review));
    }

    private Review findForModeration(Long id) {
        return reviewRepository.findForModeration(id)
                .orElseThrow(() -> new ResourceNotFoundException("Review not found"));
    }

    private User requireSuperAdmin() {
        if (!isSuperAdmin()) {
            throw new org.springframework.security.access.AccessDeniedException("Super administrator access required");
        }
        return getCurrentUser();
    }

    private boolean isSuperAdmin() {
        var authentication = org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
        return authentication != null && authentication.isAuthenticated()
                && authentication.getAuthorities().stream().anyMatch(a -> "ROLE_SUPER_ADMIN".equals(a.getAuthority()));
    }

    private User getCurrentUser() {

        org.springframework.security.core.Authentication authentication =
                org.springframework.security.core.context.SecurityContextHolder
                        .getContext()
                        .getAuthentication();

        String usernameOrEmail = authentication.getName();

        return userRepository.findByEmail(usernameOrEmail)
                .or(() -> userRepository.findByUsername(usernameOrEmail))
                .orElseThrow(() -> new ResourceNotFoundException("User not found"));
    }
}