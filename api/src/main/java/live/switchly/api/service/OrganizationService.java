package live.switchly.api.service;

import live.switchly.api.exception.NotFoundException;
import live.switchly.api.model.Membership;
import live.switchly.api.model.Organization;
import live.switchly.api.repository.MembershipRepository;
import live.switchly.api.repository.OrganizationRepository;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Service
public class OrganizationService {

    private final OrganizationRepository organizationRepository;
    private final MembershipRepository membershipRepository;

    public OrganizationService(OrganizationRepository organizationRepository,
                               MembershipRepository membershipRepository) {
        this.organizationRepository = organizationRepository;
        this.membershipRepository = membershipRepository;
    }

    public Organization create(String name) {
        Organization organization = new Organization(UUID.randomUUID(), name);
        return organizationRepository.save(organization);
    }

    public Organization findById(UUID organizationId) {
        return organizationRepository.findById(organizationId)
                .orElseThrow(() -> new NotFoundException("Organization " + organizationId + " not found"));
    }

    public List<Organization> findAll() {
        return organizationRepository.findAll();
    }

    public List<Organization> findAllForUser(UUID userId) {
        List<Organization> organizations = new ArrayList<>();
        for (Membership membership : membershipRepository.findByUserId(userId)) {
            organizations.add(findById(membership.getOrganizationId()));
        }
        return organizations;
    }
}
