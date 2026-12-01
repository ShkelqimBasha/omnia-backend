package com.omnia.backend.dto.response;

import lombok.*;

import java.time.LocalDateTime;
import java.util.List;

@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class UserResponse {

    private Long id;

    private String firstName;

    private String lastName;

    private String username;

    private String email;

    private String phone;

    private String role;

    private String status;

    private Boolean emailVerified;

    private Boolean platformAdmin;

    private Boolean organizationAdmin;

    private Boolean hasAdminAccess;

    /** Delivers for Omnia or a shop (couriers table): the web shows the courier panel. */
    private Boolean courier;

    private Long avatarFileId;

    private String avatarUrl;

    @Builder.Default
    private List<CurrentUserOrganizationResponse>
            organizations = List.of();

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}