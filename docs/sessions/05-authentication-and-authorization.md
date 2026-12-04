# Session 5 — Login and permissions (AuthN + AuthZ)

**Previous:** [Session 4B — One flag, three environments (and your first users)](04B-environments-and-signup.md)

Right now, **anyone** can call **any** endpoint. No login. Anyone who knows a flag's id can switch it off in production — for any company.

Today we fix that, by answering two questions on every request:

|                  | **Authentication** (AuthN)              | **Authorization** (AuthZ)                          |
| ---------------- | --------------------------------------- | -------------------------------------------------- |
| The question     | _Who are you?_                          | _What are you allowed to do?_                      |
| Answered by      | A login, and a token                    | Your organizations and your role in each           |
| If the answer is "no" | **401 Unauthorized**               | **404 Not Found** or **403 Forbidden**             |
| Today            | Part 1                                  | Part 2                                             |

By the end of this session:

| Endpoint | Who may call it |
| --- | --- |
| `POST /auth/signup`, `POST /auth/login` | Anyone — this is how you get in |
| `GET /me` | Any logged-in user — tells you who you are |
| `GET /orgs` | Any logged-in user — but you only see **your** organizations |
| Projects, environments, flags, switches | Members of **that** organization only |
| Create a project, add a teammate | **Admins** of that organization only |
| `GET /admin/orgs` — every company on the platform | The **Switchly team** only |

**Before you start:**
- Your code is at the end of [session 4B](04B-environments-and-signup.md#your-final-structure).
- Postgres is running (`docker compose up -d` in `infra`), and the reference app is stopped (`docker compose stop api`) so your own app can use port 8080.
- You have at least **two users from two different companies**, made with signup in 4B — we'll use Riya (Zomato) and Nikhil (Swiggy). If you don't, create them now (Step 1 shows how).
- **Use Git Bash on Windows** for today's `curl` commands — we'll keep tokens in shell variables, and those work the same in Git Bash, macOS and Linux.
- Skipped Step 19 of 4B? Add `@Transactional` to `ProjectService.create` and `FlagService.create` now. Today's `AuthService` already has it.

---

# Part 1 — Who are you?

## Step 1 — The problem

Start your app, and ask for every organization — no login, nothing:

```bash
curl http://localhost:8080/api/v1/orgs
```

```
[{"id":"69e61534-…","name":"Old Org From Session 3"},{"id":"f8cc879b-…","name":"Zomato"},{"id":"14998960-…","name":"Swiggy"}]
```

**Every company on the platform**, handed to a stranger. The same is true for every project and every flag.

If you don't have Riya and Nikhil yet, create them now:

```bash
curl -X POST http://localhost:8080/api/v1/auth/signup \
  -H "Content-Type: application/json" \
  -d '{"email": "riya@zomato.com", "password": "correct-horse-battery", "name": "Riya Sharma", "organizationName": "Zomato"}'

curl -X POST http://localhost:8080/api/v1/auth/signup \
  -H "Content-Type: application/json" \
  -d '{"email": "nikhil@swiggy.com", "password": "nikhil-password-1", "name": "Nikhil", "organizationName": "Swiggy"}'
```

And give Riya's project a flag (use the `projectId` from Riya's signup):

```bash
curl -X POST http://localhost:8080/api/v1/projects/PASTE_RIYA_PROJECT_ID/flags \
  -H "Content-Type: application/json" -d '{"key": "new-checkout", "name": "New Checkout"}'
```

---

## Step 2 — How login works: a keycard

Remember the hotel from session 1? _"In the hotel, what's the keycard? Something you're given when you check in, which the building checks — not something you tell the door about yourself."_

That's exactly how our login will work:

```
 1. Check in (once)                         2. Every door, every time
 ───────────────────                        ─────────────────────────
 POST /auth/login                           GET /api/v1/flags/…
 { email, password }                        Authorization: Bearer eyJhbGciOi…
        │                                          │
        ▼                                          ▼
 Server checks the password (bcrypt)        Server checks the card's signature
        │                                   — no password, no database lookup
        ▼                                          │
 Hands you a keycard: a TOKEN                      ▼
                                            Valid → "this is Riya"    Invalid → 401
```

- You send your **password once**, at login. After that, you send the **token**.
- The token goes in a header on every request: `Authorization: Bearer <token>`. ("Bearer" means "whoever holds this card".)
- The token **expires** — ours after 60 minutes. Then you log in again, like a keycard that stops working at checkout.

### What's inside a token

Our tokens are **JWTs** (JSON Web Tokens, said "jot"). A JWT is three pieces of text joined by dots:

```
eyJhbGciOiJIUzI1NiJ9.eyJpc3MiOiJzd2l0Y2hseSIsInN1YiI6IjE1MWEy….H6xTqM2…
└──── header ─────┘  └───────────────── payload ─────────────┘  └ signature ┘
```

- The **payload** is just JSON — who this card belongs to, and when it expires. It's encoded, **not encrypted**: anyone holding the token can read it. So **never put anything secret in a token.**
- The **signature** is made with a **secret key** that only our server knows. Change a single letter of the payload — say, to pretend to be someone else — and the signature no longer matches. The server rejects it.

> **Readable by anyone, changeable by no one.** That's a JWT. It proves who you are because only our server could have signed it.

---

## Step 3 — Add Spring Security

In `api/pom.xml`, add this at the end of the `<dependencies>` section:

```xml
        <dependency>
            <groupId>org.springframework.boot</groupId>
            <artifactId>spring-boot-starter-security-oauth2-resource-server</artifactId>
        </dependency>
```

That one dependency brings **Spring Security** (which checks every request before your controllers see it) and its built-in support for **JWTs** — both creating them and checking them.

> **Careful with older tutorials.** Spring Boot 4 **renamed** this dependency. Many tutorials say `spring-boot-starter-oauth2-resource-server` — that's the old name. Use the one above. (Don't worry about the "OAuth2" in the name. It's simply where Spring keeps its token checking.)

Reload Maven in your editor, restart the app, and try anything — even signup:

```bash
curl -i http://localhost:8080/api/v1/orgs
```

```
HTTP/1.1 401
WWW-Authenticate: Basic realm="Realm", charset="UTF-8"
```

**Everything** now answers 401. That's Spring Security's default: the moment it's added, it locks every door. Our job for the rest of Part 1 is to tell it which doors stay open, and how to check a keycard.

---

## Step 4 — The secret key

Replace `api/src/main/resources/application.yaml` with:

```yaml
spring:
  application:
    name: api
  datasource:
    url: jdbc:postgresql://localhost:15432/switchly
    username: switchly
    password: switchly
  jpa:
    hibernate:
      ddl-auto: validate

switchly:
  jwt:
    secret: local-development-secret-change-me-at-least-32-bytes
    expiry-minutes: 60
```

The new part is `switchly.jwt` — our own settings, under our own name:

| Setting | Meaning |
| --- | --- |
| `secret` | The key that signs every token. **Must be at least 32 characters** — the signing method we use (HS256) needs 256 bits. |
| `expiry-minutes` | How long a token works before you must log in again. |

> **This secret is for your laptop only.** Anyone who knows the secret can make tokens for any user. On a real server, it comes from an environment variable — `SWITCHLY_JWT_SECRET`, overriding the file, exactly like `SPRING_DATASOURCE_URL` in session 4A — and it's never in git.

---

## Step 5 — `SecurityConfig`: which doors stay open

Create a new package, `security`, next to `controller` and `service`. Inside it, create `SecurityConfig.java`:

```java
package live.switchly.api.security;

import com.nimbusds.jose.jwk.source.ImmutableSecret;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.security.web.SecurityFilterChain;

import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;

@Configuration
public class SecurityConfig {

    @Value("${switchly.jwt.secret}")
    private String jwtSecret;

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        http
                .csrf(csrf -> csrf.disable())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(HttpMethod.POST, "/api/v1/auth/signup", "/api/v1/auth/login").permitAll()
                        .requestMatchers("/error").permitAll()
                        .anyRequest().authenticated())
                .oauth2ResourceServer(oauth2 -> oauth2.jwt(Customizer.withDefaults()));
        return http.build();
    }

    @Bean
    public JwtEncoder jwtEncoder() {
        return new NimbusJwtEncoder(new ImmutableSecret<>(secretKey()));
    }

    @Bean
    public JwtDecoder jwtDecoder() {
        return NimbusJwtDecoder.withSecretKey(secretKey()).build();
    }

    private SecretKey secretKey() {
        return new SecretKeySpec(jwtSecret.getBytes(StandardCharsets.UTF_8), "HmacSHA256");
    }
}
```

Two new annotations first:
- **`@Configuration`** — "this class sets things up for Spring".
- **`@Bean`** — "the object this method returns is one Spring should create once, and hand to whoever needs it." (Just like `@Service` classes — but for objects we build ourselves.)

Now the rules in `securityFilterChain`, line by line:

| Line | Meaning |
| --- | --- |
| `csrf(csrf -> csrf.disable())` | CSRF is an attack on websites that log you in with **cookies**. We don't use cookies — our token travels in a header — so this protection doesn't apply. |
| `SessionCreationPolicy.STATELESS` | Don't remember anyone between requests. **Every** request must bring its token. |
| `requestMatchers(HttpMethod.POST, "/api/v1/auth/signup", "/api/v1/auth/login").permitAll()` | Signup and login are open to everyone — otherwise, how would you ever get a token? |
| `requestMatchers("/error").permitAll()` | When a request fails (say, broken JSON), Spring shows the error through an internal `/error` page. Without this line, a mistake sent to signup would come back as a confusing 401 instead of the real 400. |
| `anyRequest().authenticated()` | **Every other request needs a valid token.** |
| `oauth2ResourceServer(oauth2 -> oauth2.jwt(...))` | "To check a token, read it from `Authorization: Bearer …`, verify its signature and expiry." |

And the beans:
- **`jwtEncoder`** — **makes** tokens, signing them with our secret.
- **`jwtDecoder`** — **checks** tokens: is the signature ours, and is it still in date?

Both use the same `secretKey()` — the one from `application.yaml`.

---

## Step 6 — `TokenService`: making a token

In `security`, create `TokenService.java`:

```java
package live.switchly.api.security;

import live.switchly.api.model.User;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

@Service
public class TokenService {

    private final JwtEncoder jwtEncoder;
    private final long expiryMinutes;

    public TokenService(JwtEncoder jwtEncoder, @Value("${switchly.jwt.expiry-minutes}") long expiryMinutes) {
        this.jwtEncoder = jwtEncoder;
        this.expiryMinutes = expiryMinutes;
    }

    public String createToken(User user) {
        Instant now = Instant.now();
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer("switchly")
                .subject(user.getId().toString())
                .claim("email", user.getEmail())
                .issuedAt(now)
                .expiresAt(now.plus(expiryMinutes, ChronoUnit.MINUTES))
                .build();
        JwsHeader header = JwsHeader.with(MacAlgorithm.HS256).build();
        return jwtEncoder.encode(JwtEncoderParameters.from(header, claims)).getTokenValue();
    }

    public long getExpirySeconds() {
        return expiryMinutes * 60;
    }
}
```

The **claims** are the facts written on the keycard:

| Claim | In the token | Meaning |
| --- | --- | --- |
| `issuer("switchly")` | `"iss"` | Who made this token |
| `subject(...)` | `"sub"` | **Who it belongs to** — the user's id. This is the one we use. |
| `claim("email", ...)` | `"email"` | Handy to read; not used for any decision |
| `issuedAt` / `expiresAt` | `"iat"` / `"exp"` | When it was made, and when it stops working |

Notice what's **not** in it: the password, the password hash, the organization, the role. A token says **who** you are — nothing more. What you're allowed to do, we look up fresh on every request (Part 2).

---

## Step 7 — `CurrentUser`: who sent this request?

When a request arrives with a valid token, Spring Security keeps the decoded token for the rest of that request. This small class reads the user's id back out of it.

In `security`, create `CurrentUser.java`:

```java
package live.switchly.api.security;

import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;

import java.util.UUID;

@Component
public class CurrentUser {

    // The id of the user who sent this request — read from their verified token, never from the request body.
    public UUID id() {
        Jwt jwt = (Jwt) SecurityContextHolder.getContext().getAuthentication().getPrincipal();
        return UUID.fromString(jwt.getSubject());
    }
}
```

- `SecurityContextHolder` is where Spring Security keeps "who is making this request". For us, that's the decoded `Jwt`.
- `jwt.getSubject()` is the `"sub"` claim — the user's id, as text.
- `@Component` is the general version of `@Service`: "Spring, create one of these and hand it out."

> **This is the most important line of the session:** _the user comes from the verified token — never from the URL, the request body or a header the client makes up._ Everything in Part 2 is built on it.

---

## Step 8 — Login

### A new exception: `exception/UnauthorizedException.java`

```java
package live.switchly.api.exception;

public class UnauthorizedException extends RuntimeException {

    public UnauthorizedException(String message) {
        super(message);
    }
}
```

Add this method to `GlobalExceptionHandler`:

```java
    @ExceptionHandler(UnauthorizedException.class)
    @ResponseStatus(HttpStatus.UNAUTHORIZED)
    public ErrorResponse handleUnauthorized(UnauthorizedException e) {
        return ErrorResponse.of("UNAUTHORIZED", e.getMessage());
    }
```

### Request and response DTOs

New: `dto/LoginRequest.java`

```java
package live.switchly.api.dto;

import jakarta.validation.constraints.NotBlank;

public record LoginRequest(
        @NotBlank
        String email,

        @NotBlank
        String password
) {}
```

New: `dto/LoginResponse.java`

```java
package live.switchly.api.dto;

public record LoginResponse(
        String accessToken,
        String tokenType,
        long expiresIn
) {}
```

Changed: `dto/SignupResponse.java` — signup now logs you in too, so it returns a token:

```java
package live.switchly.api.dto;

import java.util.UUID;

public record SignupResponse(
        UUID userId,
        String email,
        String name,
        UUID organizationId,
        String organizationName,
        UUID projectId,
        String accessToken
) {}
```

New: `dto/MeResponse.java` — the answer to "who am I?":

```java
package live.switchly.api.dto;

import live.switchly.api.model.Role;

import java.util.List;
import java.util.UUID;

public record MeResponse(
        UUID userId,
        String email,
        String name,
        boolean platformOwner,
        List<MembershipInfo> memberships
) {

    public record MembershipInfo(UUID organizationId, String organizationName, Role role) {}
}
```

### Repositories

Replace `repository/UserRepository.java` — login needs to find a user by email:

```java
package live.switchly.api.repository;

import live.switchly.api.model.User;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

public interface UserRepository extends JpaRepository<User, UUID> {

    boolean existsByEmail(String email);

    Optional<User> findByEmail(String email);
}
```

Replace `repository/MembershipRepository.java` — `/me` needs a user's memberships:

```java
package live.switchly.api.repository;

import live.switchly.api.model.Membership;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface MembershipRepository extends JpaRepository<Membership, UUID> {

    List<Membership> findByUserId(UUID userId);
}
```

### `service/AuthService.java`

Replace the whole file:

```java
package live.switchly.api.service;

import live.switchly.api.dto.LoginRequest;
import live.switchly.api.dto.LoginResponse;
import live.switchly.api.dto.MeResponse;
import live.switchly.api.dto.SignupRequest;
import live.switchly.api.dto.SignupResponse;
import live.switchly.api.exception.ConflictException;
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
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Service
public class AuthService {

    private final UserRepository userRepository;
    private final MembershipRepository membershipRepository;
    private final OrganizationService organizationService;
    private final ProjectService projectService;
    private final TokenService tokenService;
    private final CurrentUser currentUser;
    private final PasswordEncoder passwordEncoder = new BCryptPasswordEncoder();

    public AuthService(UserRepository userRepository,
                       MembershipRepository membershipRepository,
                       OrganizationService organizationService,
                       ProjectService projectService,
                       TokenService tokenService,
                       CurrentUser currentUser) {
        this.userRepository = userRepository;
        this.membershipRepository = membershipRepository;
        this.organizationService = organizationService;
        this.projectService = projectService;
        this.tokenService = tokenService;
        this.currentUser = currentUser;
    }

    @Transactional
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

        // 5. A token, so they're logged in straight away.
        String accessToken = tokenService.createToken(user);

        return new SignupResponse(user.getId(), user.getEmail(), user.getName(),
                organization.getId(), organization.getName(), project.getId(), accessToken);
    }

    public LoginResponse login(LoginRequest request) {
        String email = request.email().trim().toLowerCase();

        // Same answer for "no such email" and "wrong password", so nobody can find out which emails have accounts.
        User user = userRepository.findByEmail(email)
                .orElseThrow(() -> new UnauthorizedException("Invalid email or password"));
        if (!passwordEncoder.matches(request.password(), user.getPasswordHash())) {
            throw new UnauthorizedException("Invalid email or password");
        }

        return new LoginResponse(tokenService.createToken(user), "Bearer", tokenService.getExpirySeconds());
    }

    public MeResponse me() {
        User user = userRepository.findById(currentUser.id())
                .orElseThrow(() -> new UnauthorizedException("This account no longer exists"));

        List<MeResponse.MembershipInfo> memberships = new ArrayList<>();
        for (Membership membership : membershipRepository.findByUserId(user.getId())) {
            Organization organization = organizationService.findById(membership.getOrganizationId());
            memberships.add(new MeResponse.MembershipInfo(organization.getId(), organization.getName(), membership.getRole()));
        }
        return new MeResponse(user.getId(), user.getEmail(), user.getName(), user.isPlatformOwner(), memberships);
    }
}
```

What's new:

| Method | What it does |
| --- | --- |
| `signup` | Same five steps as 4B — now with `@Transactional` — plus **step 5**: a token, so a new user is logged in immediately. |
| `login` | Finds the user by email, then **`passwordEncoder.matches(typed, storedHash)`** — bcrypt hashes what was typed and compares it with the stored hash. Right → a token. Wrong → 401. |
| `me` | Reads the user's id from the token (`currentUser.id()`), and returns the user with all their memberships. |

> **Why the same message for "no such email" and "wrong password"?** If we said _"no account with that email"_, anyone could type in thousands of emails and learn exactly who uses Switchly. `Invalid email or password` gives nothing away.

### `controller/AuthController.java`

Replace the whole file. The class mapping becomes `/api/v1`, so it can also hold `/me`:

```java
package live.switchly.api.controller;

import live.switchly.api.dto.LoginRequest;
import live.switchly.api.dto.LoginResponse;
import live.switchly.api.dto.MeResponse;
import live.switchly.api.dto.SignupRequest;
import live.switchly.api.dto.SignupResponse;
import live.switchly.api.service.AuthService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
public class AuthController {

    private final AuthService authService;

    public AuthController(AuthService authService) {
        this.authService = authService;
    }

    @PostMapping("/auth/signup")
    @ResponseStatus(HttpStatus.CREATED)
    public SignupResponse signup(@Valid @RequestBody SignupRequest request) {
        return authService.signup(request);
    }

    @PostMapping("/auth/login")
    public LoginResponse login(@Valid @RequestBody LoginRequest request) {
        return authService.login(request);
    }

    @GetMapping("/me")
    public MeResponse me() {
        return authService.me();
    }
}
```

---

## Step 9 — Try it

Restart the app.

### No token → 401

```bash
curl -i http://localhost:8080/api/v1/me
```

```
HTTP/1.1 401
WWW-Authenticate: Bearer resource_metadata="http://localhost:8080/.well-known/oauth-protected-resource"
```

The body is empty. Spring Security puts the reason in the `WWW-Authenticate` header: it wants a `Bearer` token.

### Wrong password → 401

```bash
curl -i -X POST http://localhost:8080/api/v1/auth/login \
  -H "Content-Type: application/json" \
  -d '{"email": "riya@zomato.com", "password": "wrong-password"}'
```

```
HTTP/1.1 401
{"error":{"code":"UNAUTHORIZED","message":"Invalid email or password"}}
```

Try an email that doesn't exist — the answer is word-for-word the same.

### Log in

```bash
curl -X POST http://localhost:8080/api/v1/auth/login \
  -H "Content-Type: application/json" \
  -d '{"email": "riya@zomato.com", "password": "correct-horse-battery"}'
```

```
{"accessToken":"eyJhbGciOiJIUzI1NiJ9.eyJpc3MiOiJzd2l0Y2hseSIs…","tokenType":"Bearer","expiresIn":3600}
```

**Copy the `accessToken` value** — the long text between the quotes, without the quotes — and keep it in a shell variable:

```bash
RIYA=paste-the-token-here
```

(A shell variable lives only in this terminal window. If you open a new terminal, log in again.)

### Read your own token

The middle part of the token is the payload. Decode it:

```bash
echo "$RIYA" | cut -d. -f2 | base64 -d
```

```
{"iss":"switchly","sub":"151a2350-9573-41e3-97b1-e28abe93f63b","exp":1796370955,"iat":1796367355,"email":"riya@zomato.com"}
```

Readable by anyone. (If `base64` complains about `invalid input` at the end, ignore it — the JSON before the complaint is the payload.) `sub` is Riya's user id; `exp` is when the token stops working, in seconds since 1970.

### `/me` — with the token

```bash
curl http://localhost:8080/api/v1/me -H "Authorization: Bearer $RIYA"
```

```json
{
  "userId": "151a2350-9573-41e3-97b1-e28abe93f63b",
  "email": "riya@zomato.com",
  "name": "Riya Sharma",
  "platformOwner": false,
  "memberships": [
    { "organizationId": "f8cc879b-…", "organizationName": "Zomato", "role": "TENANT_ADMIN" }
  ]
}
```

The server knows it's Riya — from the token alone.

### Tamper with it

Copy your token and change **one letter about five characters from the end** — that's inside the signature. Send it:

```bash
curl -i http://localhost:8080/api/v1/me -H "Authorization: Bearer PASTE_THE_CHANGED_TOKEN"
```

```
HTTP/1.1 401
WWW-Authenticate: Bearer error="invalid_token", error_description="An error occurred while attempting to decode the Jwt: Signed JWT rejected: Invalid signature", …
```

`Invalid signature`. Without the secret key, nobody can make a token the server accepts.

(Change a letter in the **middle** instead, and you'll usually get `Malformed payload` — you broke the payload's encoding before the signature was even checked. Rejected either way.)

### Signup logs you in too

Sign up a new company — the response now ends with an `accessToken`:

```bash
curl -X POST http://localhost:8080/api/v1/auth/signup \
  -H "Content-Type: application/json" \
  -d '{"email": "meera@meesho.com", "password": "meera-password-1", "name": "Meera", "organizationName": "Meesho"}'
```

```
{"userId":"…","email":"meera@meesho.com","name":"Meera","organizationId":"…","organizationName":"Meesho","projectId":"…","accessToken":"eyJhbGciOiJIUzI1NiJ9…"}
```

**Part 1 is done:** the server now knows **who** is calling. Commit your work.

---

# Part 2 — What may you touch?

## Step 10 — Logged in is not the same as allowed

Log in as **Nikhil**, from Swiggy, and keep his token:

```bash
curl -X POST http://localhost:8080/api/v1/auth/login \
  -H "Content-Type: application/json" \
  -d '{"email": "nikhil@swiggy.com", "password": "nikhil-password-1"}'
```

```bash
NIKHIL=paste-nikhil-token-here
```

Now find the id of **Riya's** flag, `new-checkout`. In psql (in `infra`: `docker compose exec postgres psql -U switchly -d switchly`):

```sql
SELECT id FROM flag WHERE key = 'new-checkout';
```

Nikhil asks for Zomato's flag:

```bash
curl -i http://localhost:8080/api/v1/flags/PASTE_ZOMATO_FLAG_ID -H "Authorization: Bearer $NIKHIL"
```

```
HTTP/1.1 200
{"id":"5cf855fb-…","projectId":"53fc9828-…","key":"new-checkout","name":"New Checkout","environments":[…]}
```

**200.** Nikhil has a perfectly valid token — he **is** Nikhil. But nothing checks whether Nikhil is **allowed** to see Zomato's flag. He could switch it on in Zomato's production just as easily, and list every company with `GET /orgs`.

This is the bug from session 1 that _"ends a company"_. Our design screens show what must happen instead:

![Tenant isolation](../ui-screens/18-isolation.png)

---

## Step 11 — The rules

A user can touch an organization's data **only if they're a member of that organization**. We find that out from the `membership` table — using the user from the token, never anything the client sends.

When the answer is no, which status code?

| Situation | Answer | Why |
| --- | --- | --- |
| Not a member of the organization | **404 Not Found** | As far as you're concerned, it doesn't exist. A 403 would say _"this exists, but it isn't yours"_ — and that's already a leak. Try id after id, and you'd map out every company's flags. |
| A member, but your role isn't enough | **403 Forbidden** | You already know this exists — you're in the same company. You're just not allowed to do this. |
| Not on the Switchly team, calling an `/admin` endpoint | **403 Forbidden** | Same: we know who you are, and the answer is no. |

> **The rule to say out loud:** _the tenant comes from the session, never from the request._

---

## Step 12 — `AccessService`: one place for every permission

### A new exception: `exception/ForbiddenException.java`

```java
package live.switchly.api.exception;

public class ForbiddenException extends RuntimeException {

    public ForbiddenException(String message) {
        super(message);
    }
}
```

Add this method to `GlobalExceptionHandler`:

```java
    @ExceptionHandler(ForbiddenException.class)
    @ResponseStatus(HttpStatus.FORBIDDEN)
    public ErrorResponse handleForbidden(ForbiddenException e) {
        return ErrorResponse.of("FORBIDDEN", e.getMessage());
    }
```

### `repository/MembershipRepository.java`

Replace it — two new questions:

```java
package live.switchly.api.repository;

import live.switchly.api.model.Membership;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface MembershipRepository extends JpaRepository<Membership, UUID> {

    List<Membership> findByUserId(UUID userId);

    boolean existsByUserIdAndOrganizationId(UUID userId, UUID organizationId);

    Optional<Membership> findByUserIdAndOrganizationId(UUID userId, UUID organizationId);
}
```

- `existsByUserIdAndOrganizationId` → _"is this user a member of this organization?"_
- `findByUserIdAndOrganizationId` → _"…and if so, with which role?"_

### New: `service/AccessService.java`

```java
package live.switchly.api.service;

import live.switchly.api.exception.ForbiddenException;
import live.switchly.api.exception.NotFoundException;
import live.switchly.api.exception.UnauthorizedException;
import live.switchly.api.model.Flag;
import live.switchly.api.model.Membership;
import live.switchly.api.model.Project;
import live.switchly.api.model.Role;
import live.switchly.api.model.User;
import live.switchly.api.repository.FlagRepository;
import live.switchly.api.repository.MembershipRepository;
import live.switchly.api.repository.ProjectRepository;
import live.switchly.api.repository.UserRepository;
import live.switchly.api.security.CurrentUser;
import org.springframework.stereotype.Service;

import java.util.UUID;

// Answers one question before every request touches data: "may the current user do this?"
// Not a member of the organization → 404, exactly as if it didn't exist.
// A member, but not allowed to do this → 403.
@Service
public class AccessService {

    private final CurrentUser currentUser;
    private final UserRepository userRepository;
    private final MembershipRepository membershipRepository;
    private final ProjectRepository projectRepository;
    private final FlagRepository flagRepository;

    public AccessService(CurrentUser currentUser,
                         UserRepository userRepository,
                         MembershipRepository membershipRepository,
                         ProjectRepository projectRepository,
                         FlagRepository flagRepository) {
        this.currentUser = currentUser;
        this.userRepository = userRepository;
        this.membershipRepository = membershipRepository;
        this.projectRepository = projectRepository;
        this.flagRepository = flagRepository;
    }

    public void checkOrganization(UUID organizationId) {
        if (!isMember(organizationId)) {
            throw new NotFoundException("Organization " + organizationId + " not found");
        }
    }

    public void checkOrganizationAdmin(UUID organizationId) {
        Membership membership = membershipRepository.findByUserIdAndOrganizationId(currentUser.id(), organizationId)
                .orElseThrow(() -> new NotFoundException("Organization " + organizationId + " not found"));
        if (membership.getRole() != Role.TENANT_ADMIN) {
            throw new ForbiddenException("Only an admin of this organization can do this");
        }
    }

    public void checkProject(UUID projectId) {
        Project project = projectRepository.findById(projectId)
                .orElseThrow(() -> new NotFoundException("Project " + projectId + " not found"));
        if (!isMember(project.getOrganizationId())) {
            throw new NotFoundException("Project " + projectId + " not found");
        }
    }

    public void checkFlag(UUID flagId) {
        Flag flag = flagRepository.findById(flagId)
                .orElseThrow(() -> new NotFoundException("Flag " + flagId + " not found"));
        if (!isMember(flag.getOrganizationId())) {
            throw new NotFoundException("Flag " + flagId + " not found");
        }
    }

    public void checkPlatformOwner() {
        User user = userRepository.findById(currentUser.id())
                .orElseThrow(() -> new UnauthorizedException("This account no longer exists"));
        if (!user.isPlatformOwner()) {
            throw new ForbiddenException("Only the Switchly team can do this");
        }
    }

    private boolean isMember(UUID organizationId) {
        return membershipRepository.existsByUserIdAndOrganizationId(currentUser.id(), organizationId);
    }
}
```

| Method | Allows | Otherwise |
| --- | --- | --- |
| `checkOrganization(orgId)` | Any member of the organization | 404 |
| `checkOrganizationAdmin(orgId)` | An **admin** of the organization | 404 if not a member, **403** if a member but not an admin |
| `checkProject(projectId)` | Any member of the project's organization | 404 |
| `checkFlag(flagId)` | Any member of the flag's organization | 404 |
| `checkPlatformOwner()` | The Switchly team (`platform_owner = true`) | 403 |

Look closely at `checkProject` and `checkFlag`. A project that **doesn't exist** and a project that belongs to **another company** throw **exactly the same** exception, with exactly the same message. From the outside, the two cases are impossible to tell apart. That's the point.

And notice where `organizationId` comes from in `checkFlag`: from the **flag's own row** — the column we put on every table back in session 3A, _"so the check is one `WHERE` away"_. Today it pays off.

---

## Step 13 — Adding teammates

Only signup creates admins. To see a **403**, we need someone with a smaller role — a teammate. An admin adds them with `POST /orgs/{orgId}/members`, giving them a role and a first password.

New: `dto/AddMemberRequest.java`

```java
package live.switchly.api.dto;

import live.switchly.api.model.Role;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record AddMemberRequest(
        @NotBlank
        @Email
        String email,

        @NotBlank
        @Size(min = 8, message = "must be at least 8 characters")
        String password,

        @NotBlank
        String name,

        @NotNull
        Role role
) {}
```

New: `dto/MemberResponse.java`

```java
package live.switchly.api.dto;

import live.switchly.api.model.Role;

import java.util.UUID;

public record MemberResponse(
        UUID userId,
        String email,
        String name,
        UUID organizationId,
        Role role
) {}
```

In `AuthService`, add two imports:

```java
import live.switchly.api.dto.AddMemberRequest;
import live.switchly.api.dto.MemberResponse;
```

and this method, at the end of the class:

```java
    @Transactional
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
```

It's signup without the new organization: a user, and a membership in an **existing** organization, with the role the admin chose. Notice it doesn't check **who** is calling — that's the controller's job, with `AccessService`, in the next step.

---

## Step 14 — Every endpoint checks first

Now each controller method starts with **one line**: an access check. If the check fails, it throws, and the method never reaches the service.

### `service/OrganizationService.java`

Replace it — `GET /orgs` needs "the organizations this user belongs to":

```java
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

    public Organization findById(UUID id) {
        return organizationRepository.findById(id)
                .orElseThrow(() -> new NotFoundException("Organization " + id + " not found"));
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
```

### `controller/OrganizationController.java`

Replace it:

```java
package live.switchly.api.controller;

import live.switchly.api.dto.AddMemberRequest;
import live.switchly.api.dto.MemberResponse;
import live.switchly.api.model.Organization;
import live.switchly.api.security.CurrentUser;
import live.switchly.api.service.AccessService;
import live.switchly.api.service.AuthService;
import live.switchly.api.service.OrganizationService;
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
    private final AccessService accessService;
    private final CurrentUser currentUser;

    public OrganizationController(OrganizationService organizationService,
                                  AuthService authService,
                                  AccessService accessService,
                                  CurrentUser currentUser) {
        this.organizationService = organizationService;
        this.authService = authService;
        this.accessService = accessService;
        this.currentUser = currentUser;
    }

    @GetMapping("/orgs")
    public List<Organization> getMine() {
        return organizationService.findAllForUser(currentUser.id());
    }

    @GetMapping("/orgs/{orgId}")
    public Organization getById(@PathVariable UUID orgId) {
        accessService.checkOrganization(orgId);
        return organizationService.findById(orgId);
    }

    @PostMapping("/orgs/{orgId}/members")
    @ResponseStatus(HttpStatus.CREATED)
    public MemberResponse addMember(@PathVariable UUID orgId, @Valid @RequestBody AddMemberRequest request) {
        accessService.checkOrganizationAdmin(orgId);
        return authService.addMember(orgId, request);
    }
}
```

Three changes:
- **`GET /orgs`** returns only **your** organizations.
- **`POST /orgs` is gone.** Organizations are created by signup, together with their first admin. An organization with nobody in it can't be managed by anyone.
- **`POST /orgs/{orgId}/members`** — admins only.

`dto/CreateOrganizationRequest.java` is no longer used by anything. **Delete it.**

### `controller/ProjectController.java`

Replace it:

```java
package live.switchly.api.controller;

import live.switchly.api.dto.CreateProjectRequest;
import live.switchly.api.model.Environment;
import live.switchly.api.model.Project;
import live.switchly.api.service.AccessService;
import live.switchly.api.service.ProjectService;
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
public class ProjectController {

    private final ProjectService projectService;
    private final AccessService accessService;

    public ProjectController(ProjectService projectService, AccessService accessService) {
        this.projectService = projectService;
        this.accessService = accessService;
    }

    @PostMapping("/orgs/{orgId}/projects")
    @ResponseStatus(HttpStatus.CREATED)
    public Project create(@PathVariable UUID orgId, @Valid @RequestBody CreateProjectRequest request) {
        accessService.checkOrganizationAdmin(orgId);
        return projectService.create(orgId, request.name());
    }

    @GetMapping("/orgs/{orgId}/projects")
    public List<Project> getAllForOrganization(@PathVariable UUID orgId) {
        accessService.checkOrganization(orgId);
        return projectService.getAllForOrganization(orgId);
    }

    @GetMapping("/projects/{projectId}")
    public Project getById(@PathVariable UUID projectId) {
        accessService.checkProject(projectId);
        return projectService.getById(projectId);
    }

    @GetMapping("/projects/{projectId}/environments")
    public List<Environment> getEnvironmentByProjectId(@PathVariable UUID projectId) {
        accessService.checkProject(projectId);
        return projectService.getEnvironments(projectId);
    }
}
```

### `controller/FlagController.java`

Replace it:

```java
package live.switchly.api.controller;

import live.switchly.api.dto.CreateFlagRequest;
import live.switchly.api.dto.FlagResponse;
import live.switchly.api.dto.UpdateFlagStateRequest;
import live.switchly.api.service.AccessService;
import live.switchly.api.service.FlagService;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1")
public class FlagController {

    private final FlagService flagService;
    private final AccessService accessService;

    public FlagController(FlagService flagService, AccessService accessService) {
        this.flagService = flagService;
        this.accessService = accessService;
    }

    @PostMapping("/projects/{projectId}/flags")
    @ResponseStatus(HttpStatus.CREATED)
    public FlagResponse create(@PathVariable UUID projectId, @Valid @RequestBody CreateFlagRequest request) {
        accessService.checkProject(projectId);
        return flagService.create(projectId, request.key(), request.name());
    }

    @GetMapping("/projects/{projectId}/flags")
    public List<FlagResponse> getAllForProject(@PathVariable UUID projectId) {
        accessService.checkProject(projectId);
        return flagService.getAllForProject(projectId);
    }

    @GetMapping("/flags/{flagId}")
    public FlagResponse getById(@PathVariable UUID flagId) {
        accessService.checkFlag(flagId);
        return flagService.getById(flagId);
    }

    @PutMapping("/flags/{flagId}/environments/{environmentId}")
    public FlagResponse setState(@PathVariable UUID flagId,
                                 @PathVariable UUID environmentId,
                                 @Valid @RequestBody UpdateFlagStateRequest request) {
        accessService.checkFlag(flagId);
        return flagService.setEnabled(flagId, environmentId, request.enabled());
    }
}
```

The whole map, in one table:

| Endpoint | Check | Who may call |
| --- | --- | --- |
| `GET /orgs` | — (shows only yours) | Anyone logged in |
| `GET /orgs/{orgId}` | `checkOrganization` | Members |
| `POST /orgs/{orgId}/members` | `checkOrganizationAdmin` | **Admins** |
| `POST /orgs/{orgId}/projects` | `checkOrganizationAdmin` | **Admins** |
| `GET /orgs/{orgId}/projects` | `checkOrganization` | Members |
| `GET /projects/{projectId}`, `…/environments`, `…/flags` | `checkProject` | Members |
| `POST /projects/{projectId}/flags` | `checkProject` | Members (developers too) |
| `GET /flags/{flagId}` | `checkFlag` | Members |
| `PUT /flags/{flagId}/environments/{environmentId}` | `checkFlag` | Members (developers too) |

Why aren't the checks inside the services? Because services are also called **from inside the server** — signup calls `projectService.create` before anyone is logged in. The controller is the one place where "a person, through the API, asked for this". So that's where we ask "are they allowed?" — once, on the first line.

> **The danger:** forget that one line on one endpoint, and that endpoint leaks across companies. In a later session we'll write a test that tries every endpoint as the wrong company, and fails the build if any of them answers.

---

## Step 15 — Try it: companies can't see each other

Restart the app. Tokens survive a restart (they're checked with the secret, not stored anywhere) — so `$RIYA` and `$NIKHIL` still work, as long as it's been less than an hour.

Nikhil asks for Zomato's flag again:

```bash
curl -i http://localhost:8080/api/v1/flags/PASTE_ZOMATO_FLAG_ID -H "Authorization: Bearer $NIKHIL"
```

```
HTTP/1.1 404
{"error":{"code":"NOT_FOUND","message":"Flag 5cf855fb-830c-4c7f-97cf-d83451f65d4a not found"}}
```

Now a flag id that **doesn't exist at all**:

```bash
curl -i http://localhost:8080/api/v1/flags/00000000-0000-0000-0000-000000000000 -H "Authorization: Bearer $NIKHIL"
```

```
HTTP/1.1 404
{"error":{"code":"NOT_FOUND","message":"Flag 00000000-0000-0000-0000-000000000000 not found"}}
```

**Same answer.** Nikhil can't even tell that Zomato's flag exists. Riya, with her own token, still gets **200** for her flag.

Each person sees only their own organizations:

```bash
curl http://localhost:8080/api/v1/orgs -H "Authorization: Bearer $NIKHIL"
```

```
[{"id":"14998960-…","name":"Swiggy"}]
```

```bash
curl http://localhost:8080/api/v1/orgs -H "Authorization: Bearer $RIYA"
```

```
[{"id":"f8cc879b-…","name":"Zomato"}]
```

Try anything of Zomato's as Nikhil — the organization, its projects, its environments, switching its flag on — **404** every time.

> **Where did "Old Org From Session 3" go?** Organizations made with the old `POST /orgs` have **no members** — nobody signed up for them. So no tenant can see them. Only the Switchly team can, in Step 17.

---

## Step 16 — Try it: admins and developers

Riya adds **Arjun** to Zomato, as a **developer**. Use Zomato's id from `GET /orgs`:

```bash
curl -i -X POST http://localhost:8080/api/v1/orgs/PASTE_ZOMATO_ORG_ID/members \
  -H "Authorization: Bearer $RIYA" -H "Content-Type: application/json" \
  -d '{"email": "arjun@zomato.com", "password": "arjun-password-1", "name": "Arjun", "role": "TENANT_DEVELOPER"}'
```

```
HTTP/1.1 201
{"userId":"842588e5-…","email":"arjun@zomato.com","name":"Arjun","organizationId":"f8cc879b-…","role":"TENANT_DEVELOPER"}
```

Arjun logs in with the password Riya gave him (`POST /auth/login`, as in Step 9). Keep his token:

```bash
ARJUN=paste-arjun-token-here
```

What can a developer do?

| Arjun tries… | Result |
| --- | --- |
| Create a flag in Zomato's project | **201** — developers build features |
| Turn a Zomato flag on in `dev` | **200** |
| Create a project in Zomato | **403** — `Only an admin of this organization can do this` |
| Add another member to Zomato | **403** — same |

For example:

```bash
curl -i -X POST http://localhost:8080/api/v1/orgs/PASTE_ZOMATO_ORG_ID/projects \
  -H "Authorization: Bearer $ARJUN" -H "Content-Type: application/json" \
  -d '{"name": "Restaurant App"}'
```

```
HTTP/1.1 403
{"error":{"code":"FORBIDDEN","message":"Only an admin of this organization can do this"}}
```

The same request with `$RIYA` → **201**.

And if **Nikhil** tries to add someone to Zomato? **404** — he isn't a member, so for him, Zomato doesn't exist. Not even "forbidden".

---

## Step 17 — The Switchly team

Remember why we started: _"We shouldn't allow fetching all organizations for everyone. Only Switchly admins."_ Those are the users with `platform_owner = true`.

New: `controller/AdminController.java`

```java
package live.switchly.api.controller;

import live.switchly.api.model.Organization;
import live.switchly.api.service.AccessService;
import live.switchly.api.service.OrganizationService;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

// Endpoints for the Switchly team only. Everything that reads across companies lives under /admin.
@RestController
@RequestMapping("/api/v1/admin")
public class AdminController {

    private final OrganizationService organizationService;
    private final AccessService accessService;

    public AdminController(OrganizationService organizationService, AccessService accessService) {
        this.organizationService = organizationService;
        this.accessService = accessService;
    }

    @GetMapping("/orgs")
    public List<Organization> getAllOrganizations() {
        accessService.checkPlatformOwner();
        return organizationService.findAll();
    }
}
```

Reading across companies is the most dangerous thing this system can do. So it lives behind **one** path prefix, `/admin`, guarded by **one** check — one place to get right, and one place to review.

Restart. Riya tries it:

```bash
curl -i http://localhost:8080/api/v1/admin/orgs -H "Authorization: Bearer $RIYA"
```

```
HTTP/1.1 403
{"error":{"code":"FORBIDDEN","message":"Only the Switchly team can do this"}}
```

Now make yourself a member of the Switchly team. First, sign up like anyone else — you get an organization called "Switchly":

```bash
curl -X POST http://localhost:8080/api/v1/auth/signup \
  -H "Content-Type: application/json" \
  -d '{"email": "you@switchly.live", "password": "switchly-team-1", "name": "Your Name", "organizationName": "Switchly"}'
```

```bash
ADMIN=paste-the-accessToken-from-that-response
```

Then promote yourself — **in psql, not through the API**:

```sql
UPDATE app_user SET platform_owner = true WHERE email = 'you@switchly.live';
```

```bash
curl http://localhost:8080/api/v1/admin/orgs -H "Authorization: Bearer $ADMIN"
```

```
[{"id":"…","name":"Old Org From Session 3"},{"id":"…","name":"Zomato"},{"id":"…","name":"Swiggy"},{"id":"…","name":"Meesho"},{"id":"…","name":"Switchly"}]
```

**Every** company, including the old one with no members. And you didn't need a new token: `checkPlatformOwner` reads `platform_owner` from the database on every request, not from the token.

Two things worth noticing:

- **There is no API to make someone a platform owner.** The most powerful role in the system is granted only by someone with direct database access. If there were an endpoint for it, a single bug in that endpoint would hand out the keys to every company.
- **The Switchly team still can't read Zomato's flags** through the normal endpoints — try `GET /flags/{zomato flag id}` with `$ADMIN`: **404**. You're not a member of Zomato. The team sees the list of companies, not their data — exactly like our owner screen, _"what we deliberately can't see"_:

![Owner tenant detail](../ui-screens/14-owner-tenant-detail.png)

---

## Step 18 — What changed today

| | Files |
| --- | --- |
| **New package `security`** | `SecurityConfig`, `TokenService`, `CurrentUser` |
| **New service** | `AccessService` |
| **New controller** | `AdminController` |
| **New DTOs** | `LoginRequest`, `LoginResponse`, `MeResponse`, `AddMemberRequest`, `MemberResponse` |
| **New exceptions** | `UnauthorizedException` (401), `ForbiddenException` (403) |
| **Changed** | `pom.xml`, `application.yaml`, `GlobalExceptionHandler`, `SignupResponse`, `UserRepository`, `MembershipRepository`, `AuthService`, `OrganizationService`, `AuthController`, `OrganizationController`, `ProjectController`, `FlagController` |
| **Deleted** | `CreateOrganizationRequest` |
| **Unchanged** | `ProjectService`, `FlagService`, every entity, every migration — no database change today |

> **The reference app needs a token now too.** Once the instructor publishes today's version, the `curl` examples in session 4A only work with `-H "Authorization: Bearer …"` — log in first.

---

## Your final structure

```
api/src/main/java/live/switchly/api/
├── controller/
│   ├── AdminController.java               ← new
│   ├── AuthController.java                ← changed: login, /me
│   ├── FlagController.java                ← changed: access checks
│   ├── OrganizationController.java        ← changed: mine only, members, no POST /orgs
│   └── ProjectController.java             ← changed: access checks
├── dto/
│   ├── AddMemberRequest.java              ← new
│   ├── LoginRequest.java                  ← new
│   ├── LoginResponse.java                 ← new
│   ├── MeResponse.java                    ← new
│   ├── MemberResponse.java                ← new
│   ├── SignupResponse.java                ← changed: accessToken
│   └── … (CreateOrganizationRequest.java deleted)
├── exception/
│   ├── ForbiddenException.java            ← new
│   ├── UnauthorizedException.java         ← new
│   └── GlobalExceptionHandler.java        ← changed: 401 and 403
├── repository/
│   ├── MembershipRepository.java          ← changed
│   └── UserRepository.java                ← changed
├── security/                              ← new package
│   ├── CurrentUser.java
│   ├── SecurityConfig.java
│   └── TokenService.java
└── service/
    ├── AccessService.java                 ← new
    ├── AuthService.java                   ← changed: login, me, addMember
    └── OrganizationService.java           ← changed: findAllForUser
```

---

## New words

| Word | Meaning |
| --- | --- |
| **Authentication (AuthN)** | Finding out **who** is making a request. Fails with 401. |
| **Authorization (AuthZ)** | Deciding what that person may **do**. Fails with 403 — or 404 when they mustn't even know it exists. |
| **Token** | A keycard the server hands you at login. You send it with every request instead of your password. |
| **JWT** | JSON Web Token: header, payload and signature, joined by dots. Readable by anyone, changeable by no one. |
| **Claim** | One fact inside a token: `sub`, `exp`, `email`… |
| **Signature** | Proof, made with the server's secret key, that the token wasn't changed. |
| **Bearer token** | A token sent as `Authorization: Bearer <token>`. Whoever holds it is treated as its owner — so keep it secret. |
| **Spring Security** | The part of Spring that checks every request before it reaches your controllers. |
| **`@Configuration` / `@Bean`** | A class that sets things up / an object Spring creates once and hands to whoever needs it. |
| **Stateless** | The server remembers nothing between requests; every request proves who it is again. |
| **Role** | What a member may do inside one organization: `TENANT_ADMIN` or `TENANT_DEVELOPER`. |
| **Platform owner** | A member of the Switchly team. Can list every company — but not read their data. |

---

## If something goes wrong

| You see | Fix |
| --- | --- |
| Every request — even signup — answers **401** with `WWW-Authenticate: Basic realm="Realm"` | Spring Security is on, but your `SecurityConfig` isn't being used. Check it has `@Configuration`, the method has `@Bean`, and the file is inside `live.switchly.api` (in the `security` package). |
| Maven can't find `spring-boot-starter-oauth2-resource-server` | That's the old name. In Spring Boot 4 it's `spring-boot-starter-security-oauth2-resource-server` (Step 3). |
| Login or signup answers **500**, and the log says `The secret length must be at least 256 bits` | Your `switchly.jwt.secret` is too short. Make it at least 32 characters. |
| **401** with `Invalid signature` | The token was changed or copied wrong — or the app restarted with a **different** secret. Log in again. |
| **401** with `Jwt expired at …` | Your token is older than `expiry-minutes`. Log in again and update your variable (`RIYA=…`). |
| **401** with `Malformed payload` or `Bearer token is malformed` | Part of the token is missing or changed — usually a bad copy-paste. Copy the whole `accessToken` value, without the quotes. |
| **401** with just `WWW-Authenticate: Bearer resource_metadata=…`, although you sent a token | The server didn't see a token. Check the header is exactly `Authorization: Bearer <token>` — with the word `Bearer` and one space — and that the variable isn't empty: `echo $RIYA`. |
| A mistake in a signup or login request (like broken JSON) answers **401** instead of **400** | You missed `.requestMatchers("/error").permitAll()` in `SecurityConfig`. |
| **404** for something you're sure exists | You're not a member of its organization. Check who you are: `curl …/me -H "Authorization: Bearer $RIYA"`. |
| **403** `Only an admin of this organization can do this` | You're logged in as a developer. Use an admin's token. |
| **403** `Only the Switchly team can do this` | Your user's `platform_owner` is false. Run the `UPDATE` in Step 17. |
| `GET /orgs` returns `[]` | This user isn't a member of any organization. |
| **405** on `POST /orgs` | That endpoint is gone. Organizations are created by `POST /auth/signup`. |
| `APPLICATION FAILED TO START` … `required a bean of type '…JwtEncoder' that could not be found` | The `jwtEncoder` method in `SecurityConfig` is missing `@Bean` (or `SecurityConfig` is missing `@Configuration`). |

---

## Homework

1. **See who's in your company.** Add `GET /api/v1/orgs/{orgId}/members` — any **member** may call it; it lists every member with their role. You'll need a new repository method, a service method and a controller method.

   <details>
   <summary>Answer</summary>

   In `MembershipRepository`:

   ```java
   List<Membership> findByOrganizationId(UUID organizationId);
   ```

   In `AuthService`:

   ```java
   public List<MemberResponse> getMembers(UUID organizationId) {
       List<MemberResponse> members = new ArrayList<>();
       for (Membership membership : membershipRepository.findByOrganizationId(organizationId)) {
           User user = userRepository.findById(membership.getUserId()).orElseThrow();
           members.add(new MemberResponse(user.getId(), user.getEmail(), user.getName(), organizationId, membership.getRole()));
       }
       return members;
   }
   ```

   In `OrganizationController`:

   ```java
   @GetMapping("/orgs/{orgId}/members")
   public List<MemberResponse> getMembers(@PathVariable UUID orgId) {
       accessService.checkOrganization(orgId);
       return authService.getMembers(orgId);
   }
   ```

   Riya and Arjun both see `riya@zomato.com (TENANT_ADMIN)` and `arjun@zomato.com (TENANT_DEVELOPER)`. Nikhil gets 404.
   </details>

2. **Watch a token expire.** Set `expiry-minutes: 1`, restart, log in, and call `/me` every 30 seconds. When does it start answering 401? (Hint: it's not exactly 1 minute.) Put it back to 60 afterwards.

   <details>
   <summary>Answer</summary>

   After about **2 minutes**. Spring allows 60 seconds of "clock skew" — two computers' clocks are never perfectly in sync, so a token is accepted for up to a minute past its `exp`.
   </details>

3. **Think, don't code.** Our token contains the user's id, but **not** their organizations or roles — we look those up in the database on every request. What would go wrong if we put the role in the token instead, and Riya changed Arjun from admin back to developer?

   <details>
   <summary>Answer</summary>

   Arjun's old token would still say "admin" until it expired — up to an hour of admin powers he no longer has. Looking the role up on every request means a change takes effect on his very next request. (The cost is one small database query per request — worth it.)
   </details>

---

## Checkpoint

- ✅ Without a token, every endpoint except signup and login answers **401**.
- ✅ `POST /auth/login` returns a token; `/me` with that token knows who you are.
- ✅ You can decode a token's payload, and you've seen a changed token rejected.
- ✅ Nikhil gets **404** for anything of Zomato's — the same answer as for something that doesn't exist.
- ✅ Arjun (developer) can create and switch flags, but gets **403** creating a project.
- ✅ `GET /orgs` shows only your organizations; `/admin/orgs` works only for the Switchly team.
- ✅ You can explain the difference between 401, 403 and 404 — and why the tenant comes from the session, never from the request.
