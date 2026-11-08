package com.scigraphrag.core.modules.identity.jwt;

import com.scigraphrag.core.modules.identity.enums.UserStatus;
import com.scigraphrag.core.modules.identity.repository.UserJpaRepository;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class AccessTokenAccountValidator implements OAuth2TokenValidator<Jwt> {
    private static final OAuth2Error INVALID =
            new OAuth2Error("invalid_token", "Token has been revoked", null);

    private final UserJpaRepository users;

    @Override
    public OAuth2TokenValidatorResult validate(Jwt token) {
        try {
            UUID userId = UUID.fromString(token.getSubject());
            Number version = token.getClaim("ver");
            boolean valid =
                    version != null
                            && users.findById(userId)
                                    .filter(user -> user.getStatus() == UserStatus.ACTIVE)
                                    .filter(user -> user.getSoftDeletedAt() == null)
                                    .filter(user -> user.getTokenVersion() == version.intValue())
                                    .isPresent();
            return valid
                    ? OAuth2TokenValidatorResult.success()
                    : OAuth2TokenValidatorResult.failure(INVALID);
        } catch (RuntimeException exception) {
            return OAuth2TokenValidatorResult.failure(INVALID);
        }
    }
}
