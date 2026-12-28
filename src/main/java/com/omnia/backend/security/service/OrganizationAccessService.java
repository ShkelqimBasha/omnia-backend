package com.omnia.backend.security.service;

import com.omnia.backend.entity.OrganizationCategoryPermission;
import com.omnia.backend.entity.OrganizationMember;
import com.omnia.backend.entity.User;
import com.omnia.backend.enums.OrganizationMemberStatus;
import com.omnia.backend.enums.OrganizationPermissionStatus;
import com.omnia.backend.repository.OrganizationCategoryPermissionRepository;
import com.omnia.backend.repository.OrganizationMemberRepository;
import com.omnia.backend.security.integration.IntegrationAuthentication;
import com.omnia.backend.security.integration.IntegrationPrincipal;
import com.omnia.backend.security.integration.IntegrationScope;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class OrganizationAccessService {

    private final CurrentUserService currentUserService;

    private final OrganizationMemberRepository
            memberRepository;

    private final OrganizationCategoryPermissionRepository
            permissionRepository;

    public OrganizationAccessService(
            CurrentUserService currentUserService,
            OrganizationMemberRepository memberRepository,
            OrganizationCategoryPermissionRepository
                    permissionRepository
    ) {
        this.currentUserService = currentUserService;
        this.memberRepository = memberRepository;
        this.permissionRepository = permissionRepository;
    }

    @Transactional(readOnly = true)
    public void requireCanCreateProduct(
            Long organizationId,
            Long categoryId
    ) {
        IntegrationPrincipal integration = integrationPrincipal();
        if (integration != null) {
            // An integration token stands for its shop, not for a member: the shop's own
            // category permissions still decide.
            requireIntegrationShop(integration, organizationId);
            if (!requireCategoryPermission(organizationId, categoryId).allowsCreate()) {
                throw new AccessDeniedException(
                        "The organization cannot create "
                                + "products in this category"
                );
            }
            return;
        }

        User currentUser =
                currentUserService.requireCurrentUser();

        if (currentUserService.hasPlatformAdminAccess(
                currentUser
        )) {
            return;
        }

        requireProductManager(
                currentUser,
                organizationId
        );

        OrganizationCategoryPermission permission =
                requireCategoryPermission(
                        organizationId,
                        categoryId
                );

        if (!permission.allowsCreate()) {
            throw new AccessDeniedException(
                    "The organization cannot create "
                            + "products in this category"
            );
        }
    }

    @Transactional(readOnly = true)
    public void requireCanUpdateProduct(
            Long organizationId,
            Long categoryId
    ) {
        IntegrationPrincipal integration = integrationPrincipal();
        if (integration != null) {
            // An integration token stands for its shop, not for a member: the shop's own
            // category permissions still decide.
            requireIntegrationShop(integration, organizationId);
            if (!requireCategoryPermission(organizationId, categoryId).allowsUpdate()) {
                throw new AccessDeniedException(
                        "The organization cannot update "
                                + "products in this category"
                );
            }
            return;
        }

        User currentUser =
                currentUserService.requireCurrentUser();

        if (currentUserService.hasPlatformAdminAccess(
                currentUser
        )) {
            return;
        }

        requireProductManager(
                currentUser,
                organizationId
        );

        OrganizationCategoryPermission permission =
                requireCategoryPermission(
                        organizationId,
                        categoryId
                );

        if (!permission.allowsUpdate()) {
            throw new AccessDeniedException(
                    "The organization cannot update "
                            + "products in this category"
            );
        }
    }

    @Transactional(readOnly = true)
    public void requireCanDeleteProduct(
            Long organizationId,
            Long categoryId
    ) {
        User currentUser =
                currentUserService.requireCurrentUser();

        if (currentUserService.hasPlatformAdminAccess(
                currentUser
        )) {
            return;
        }

        requireProductManager(
                currentUser,
                organizationId
        );

        OrganizationCategoryPermission permission =
                requireCategoryPermission(
                        organizationId,
                        categoryId
                );

        if (!permission.allowsDelete()) {
            throw new AccessDeniedException(
                    "The organization cannot delete "
                            + "products in this category"
            );
        }
    }

    @Transactional(readOnly = true)
    public void requireCanManageOrders(
            Long organizationId
    ) {
        User currentUser =
                currentUserService.requireCurrentUser();

        if (currentUserService
                .hasPlatformAdminAccess(currentUser)) {
            return;
        }

        OrganizationMember member =
                requireActiveMember(
                        currentUser,
                        organizationId
                );

        if (!member.getOrganization().isActive()) {
            throw new AccessDeniedException(
                    "Organization is not active"
            );
        }

        if (!member.canManageOrders()) {
            throw new AccessDeniedException(
                    "Order management permission is required"
            );
        }
    }
    @Transactional(readOnly = true)
    public void requireCanManageCoupons(
            Long organizationId
    ) {
        User currentUser =
                currentUserService.requireCurrentUser();

        if (currentUserService
                .hasPlatformAdminAccess(currentUser)) {
            return;
        }

        OrganizationMember member =
                requireActiveMember(
                        currentUser,
                        organizationId
                );

        if (!member.getOrganization().isActive()) {
            throw new AccessDeniedException(
                    "Organization is not active"
            );
        }

        if (!member.canManageCoupons()) {
            throw new AccessDeniedException(
                    "Coupon management permission is required"
            );
        }
    }
    @Transactional(readOnly = true)
    public void requireCanManageMembers(
            Long organizationId
    ) {
        User currentUser =
                currentUserService.requireCurrentUser();

        if (currentUserService.hasPlatformAdminAccess(
                currentUser
        )) {
            return;
        }

        OrganizationMember member =
                requireActiveMember(
                        currentUser,
                        organizationId
                );

        if (!member.canManageMembers()) {
            throw new AccessDeniedException(
                    "Only the organization owner can "
                            + "manage members"
            );
        }
    }
    @Transactional(readOnly = true)
    public void requireCanAccessOrganization(
            Long organizationId
    ) {
        validatePositiveId(
                organizationId,
                "Organization id"
        );

        User currentUser =
                currentUserService.requireCurrentUser();

        if (currentUserService.hasPlatformAdminAccess(
                currentUser
        )) {
            return;
        }

        requireActiveMember(
                currentUser,
                organizationId
        );
    }

    /**
     * Whether the caller may see hidden (INACTIVE) products of this organization:
     * a platform admin, or an active member of the organization. Never throws;
     * anonymous callers and other users get false.
     */
    @Transactional(readOnly = true)
    public boolean canSeeHiddenProducts(
            Long organizationId
    ) {
        User currentUser = currentUserService.findCurrentUser().orElse(null);
        if (currentUser == null || currentUser.getId() == null) {
            return false;
        }
        if (currentUserService.hasPlatformAdminAccess(currentUser)) {
            return true;
        }
        if (organizationId == null || organizationId <= 0) {
            return false;
        }
        return memberRepository
                .findByOrganizationIdAndUserIdAndStatus(
                        organizationId,
                        currentUser.getId(),
                        OrganizationMemberStatus.ACTIVE
                )
                .isPresent();
    }

    @Transactional(readOnly = true)
    public boolean hasOrganizationAdminAccess(
            User user
    ) {
        if (user == null || user.getId() == null) {
            return false;
        }

        if (currentUserService.hasPlatformAdminAccess(user)) {
            return true;
        }

        return memberRepository
                .findAllByUserIdAndStatusOrderByOrganizationNameAsc(
                        user.getId(),
                        OrganizationMemberStatus.ACTIVE
                )
                .stream()
                .anyMatch(OrganizationMember::canManageProducts);
    }

    private void requireProductManager(
            User currentUser,
            Long organizationId
    ) {
        OrganizationMember member =
                requireActiveMember(
                        currentUser,
                        organizationId
                );

        if (!member.getOrganization().isActive()) {
            throw new AccessDeniedException(
                    "Organization is not active"
            );
        }

        if (!member.canManageProducts()) {
            throw new AccessDeniedException(
                    "Product management permission is required"
            );
        }
    }

    private OrganizationMember requireActiveMember(
            User currentUser,
            Long organizationId
    ) {
        validatePositiveId(
                organizationId,
                "Organization id"
        );

        return memberRepository
                .findByOrganizationIdAndUserIdAndStatus(
                        organizationId,
                        currentUser.getId(),
                        OrganizationMemberStatus.ACTIVE
                )
                .orElseThrow(() ->
                        new AccessDeniedException(
                                "You are not an active member "
                                        + "of this organization"
                        )
                );
    }

    private IntegrationPrincipal integrationPrincipal() {
        Authentication authentication =
                SecurityContextHolder.getContext().getAuthentication();
        return authentication instanceof IntegrationAuthentication integration
                ? integration.getPrincipal()
                : null;
    }

    private void requireIntegrationShop(
            IntegrationPrincipal principal,
            Long organizationId
    ) {
        validatePositiveId(
                organizationId,
                "Organization id"
        );
        if (principal.organizationId() != organizationId) {
            throw new AccessDeniedException(
                    "This token belongs to another organization"
            );
        }
        principal.require(IntegrationScope.PRODUCTS_WRITE);
    }

    private OrganizationCategoryPermission
    requireCategoryPermission(
            Long organizationId,
            Long categoryId
    ) {
        validatePositiveId(
                categoryId,
                "Category id"
        );

        return permissionRepository
                .findByOrganizationIdAndCategoryIdAndStatus(
                        organizationId,
                        categoryId,
                        OrganizationPermissionStatus.ACTIVE
                )
                .orElseThrow(() ->
                        new AccessDeniedException(
                                "The category is not assigned "
                                        + "to this organization"
                        )
                );
    }

    private void validatePositiveId(
            Long id,
            String fieldName
    ) {
        if (id == null || id <= 0) {
            throw new IllegalArgumentException(
                    fieldName + " must be positive"
            );
        }
    }
}