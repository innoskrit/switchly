package live.switchly.api.controller;

import live.switchly.api.dto.AddMemberRequest;
import live.switchly.api.dto.MemberResponse;
import live.switchly.api.model.Organization;
import live.switchly.api.security.CurrentUser;
import live.switchly.api.service.AuthService;
import live.switchly.api.service.OrganizationService;
import live.switchly.api.service.PermissionService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1")
public class OrganizationController {

    private final OrganizationService organizationService;
    private final AuthService authService;
    private final PermissionService permissionService;
    private final CurrentUser currentUser;

    public OrganizationController(OrganizationService organizationService,
                                  AuthService authService,
                                  PermissionService permissionService,
                                  CurrentUser currentUser) {
        this.organizationService = organizationService;
        this.authService = authService;
        this.permissionService = permissionService;
        this.currentUser = currentUser;
    }

    @GetMapping("/orgs")
    public List<Organization> getMine() {
        return organizationService.findAllForUser(currentUser.id());
    }

    @GetMapping("/orgs/{orgId}")
    public Organization getById(@PathVariable UUID orgId) {
        permissionService.checkOrganization(orgId);
        return organizationService.findById(orgId);
    }

    @PostMapping("/orgs/{orgId}/members")
    @ResponseStatus(HttpStatus.CREATED)
    public MemberResponse addMember(@PathVariable UUID orgId, @Valid @RequestBody AddMemberRequest request) {
        permissionService.checkOrganizationAdmin(orgId);
        return authService.addMember(orgId, request);
    }
}
