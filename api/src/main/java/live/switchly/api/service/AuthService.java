package live.switchly.api.service;

import live.switchly.api.dto.*;
import live.switchly.api.exception.ConflictException;
import live.switchly.api.exception.NotFoundException;
import live.switchly.api.exception.UnauthorizedException;
import live.switchly.api.model.Membership;
import live.switchly.api.model.Organization;
import live.switchly.api.model.Project;
import live.switchly.api.model.Role;
import live.switchly.api.model.User;
import live.switchly.api.repository.MembershipRepository;
import live.switchly.api.repository.UserRepository;
import live.switchly.api.security.CurrentUser;
import live.switchly.api.security.TokenService;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Service
public class AuthService {

    private final UserRepository userRepository;
    private final MembershipRepository membershipRepository;
    private final OrganizationService organizationService;
    private final ProjectService projectService;
    private final PasswordEncoder passwordEncoder = new BCryptPasswordEncoder();
    private final TokenService tokenService;

    public AuthService(UserRepository userRepository,
                       MembershipRepository membershipRepository,
                       OrganizationService organizationService,
                       ProjectService projectService,
                       TokenService tokenService) {
        this.userRepository = userRepository;
        this.membershipRepository = membershipRepository;
        this.organizationService = organizationService;
        this.projectService = projectService;
        this.tokenService = tokenService;
    }

    public SignupResponse signup(SignupRequest request) {
        String email = request.email().trim().toLowerCase();
        if (userRepository.existsByEmail(email)) {
            throw new ConflictException("An account with email '" + email + "' already exists");
        }

        // 1. The user. We store a hash of the password, never the password itself.
        String passwordHash = passwordEncoder.encode(request.password());
        User user = userRepository.save(new User(UUID.randomUUID(), email, passwordHash, request.name()));

        // 2. Their organization.
        Organization organization = organizationService.create(request.organizationName());

        // 3. The link between them: this user is an admin of this organization.
        membershipRepository.save(new Membership(UUID.randomUUID(), user.getId(), organization.getId(), Role.TENANT_ADMIN));

        // 4. A first project, which also creates dev, staging and prod.
        Project project = projectService.create(organization.getId(), "Default Project");

        String token = tokenService.createToken(user);

        return new SignupResponse(user.getId(), user.getEmail(), user.getName(),
                organization.getId(), organization.getName(), project.getId(), token);
    }

    public LoginResponse login(LoginRequest request) {
        String email = request.email().trim().toLowerCase();

        User user = userRepository.findByEmail(email).orElseThrow(() -> new UnauthorizedException("Invalid email or password"));
        if(!passwordEncoder.matches(request.password(), user.getPasswordHash())) {
            throw new UnauthorizedException("Invalid email or password");
        }

        String token = tokenService.createToken(user);

        return new LoginResponse(token, "Bearer", tokenService.getExpirySeconds());
    }

    public MeResponse me() {
        CurrentUser currentUser = new CurrentUser();
        User user = userRepository.findById(currentUser.id()).orElseThrow(() -> new NotFoundException("User not found"));

        List<Membership> membershipList = membershipRepository.findByUserId(currentUser.id());
        List<MeResponse.MembershipInfo> membershipInfo = new ArrayList<>();
        for(Membership membership : membershipList) {
            Organization organization = organizationService.findById(membership.getOrganizationId());
            membershipInfo.add(new MeResponse.MembershipInfo(membership.getOrganizationId(), organization.getName(), membership.getRole()));
        }
        return new MeResponse(user.getId(), user.getEmail(), user.getName(), user.isPlatformOwner(), membershipInfo);
    }

    public MemberResponse addMember(UUID organizationId, AddMemberRequest request) {
        String email = request.email().trim().toLowerCase();
        if (userRepository.existsByEmail(email)) {
            throw new ConflictException("An account with email '" + email + "' already exists");
        }

        String passwordHash = passwordEncoder.encode(request.password());
        User user = userRepository.save(new User(UUID.randomUUID(), email, passwordHash, request.name()));
        membershipRepository.save(new Membership(UUID.randomUUID(), user.getId(), organizationId, request.role()));

        return new MemberResponse(user.getId(), user.getEmail(), user.getName(), organizationId, request.role());
    }
}