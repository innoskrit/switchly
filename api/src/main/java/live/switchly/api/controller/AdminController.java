package live.switchly.api.controller;

import live.switchly.api.model.Organization;
import live.switchly.api.service.OrganizationService;
import live.switchly.api.service.PermissionService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

// Endpoints for the Switchly team only. Everything that reads across companies lives under /admin.
@RestController
@RequestMapping("/api/v1/admin")
public class AdminController {

    private final OrganizationService organizationService;
    private final PermissionService permissionService;

    public AdminController(OrganizationService organizationService, PermissionService permissionService) {
        this.organizationService = organizationService;
        this.permissionService = permissionService;
    }

    @GetMapping("/orgs")
    public List<Organization> getAllOrganizations() {
        permissionService.isPlatformOwner();
        return organizationService.findAll();
    }
}
