package com.rockfort.fulfillment.identity;

import com.rockfort.fulfillment.common.ApiException;
import com.rockfort.fulfillment.identity.IdentityDtos.LoginRequest;
import com.rockfort.fulfillment.identity.IdentityDtos.MeResponse;
import com.rockfort.fulfillment.identity.IdentityDtos.TokenResponse;
import com.rockfort.fulfillment.security.CurrentUser;
import com.rockfort.fulfillment.security.JwtService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Auth")
@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {

    private final UserRepository users;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;
    /** Hash of a random string: used to spend the same BCrypt time when the email is unknown. */
    private final String dummyHash;

    public AuthController(UserRepository users, PasswordEncoder passwordEncoder, JwtService jwtService) {
        this.users = users;
        this.passwordEncoder = passwordEncoder;
        this.jwtService = jwtService;
        this.dummyHash = passwordEncoder.encode("timing-equaliser-not-a-real-password");
    }

    @Operation(summary = "Log in with email + password, receive a JWT access token")
    @PostMapping("/login")
    public TokenResponse login(@Valid @RequestBody LoginRequest req) {
        User user = users.findByEmailIgnoreCase(req.email()).filter(User::isEnabled).orElse(null);
        // always run BCrypt, so response time does not reveal whether the email exists
        boolean ok = passwordEncoder.matches(req.password(), user != null ? user.getPasswordHash() : dummyHash);
        if (user == null || !ok) {
            throw ApiException.unauthorized("Invalid email or password"); // same message for both cases
        }
        return new TokenResponse(jwtService.issue(user), "Bearer", jwtService.ttlSeconds(), user.getRole());
    }

    @Operation(summary = "Who am I? (works for JWT and API key)")
    @GetMapping("/me")
    public MeResponse me() {
        return MeResponse.from(CurrentUser.get());
    }
}
