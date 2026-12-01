package com.omnia.backend.controller;

import com.omnia.backend.service.impl.MemberInviteService;
import jakarta.validation.constraints.Positive;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** Company invitations: the invited user answers; the company can take one back. */
@RestController
@Validated
public class MemberInviteController {

    private final MemberInviteService invites;

    public MemberInviteController(MemberInviteService invites) {
        this.invites = invites;
    }

    @GetMapping("/api/account/company-invites")
    public List<MemberInviteService.InviteView> mine() {
        return invites.mine();
    }

    @PostMapping("/api/account/company-invites/{memberId}/accept")
    public ResponseEntity<Void> accept(@PathVariable @Positive long memberId) {
        invites.accept(memberId);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/api/account/company-invites/{memberId}/decline")
    public ResponseEntity<Void> decline(@PathVariable @Positive long memberId) {
        invites.decline(memberId);
        return ResponseEntity.noContent().build();
    }

    @DeleteMapping("/api/organizations/{organizationId}/members/{memberId}/invite")
    public ResponseEntity<Void> cancel(@PathVariable @Positive long organizationId,
                                       @PathVariable @Positive long memberId) {
        invites.cancel(organizationId, memberId);
        return ResponseEntity.noContent().build();
    }
}
