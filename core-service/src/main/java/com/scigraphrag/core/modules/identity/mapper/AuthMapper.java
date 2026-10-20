package com.scigraphrag.core.modules.identity.mapper;

import com.scigraphrag.core.config.mapping.CoreMapperConfig;
import com.scigraphrag.core.modules.identity.dto.response.OtpChallengeResponse;
import com.scigraphrag.core.modules.identity.dto.response.TokenResponse;
import com.scigraphrag.core.modules.identity.dto.response.UserResponse;
import com.scigraphrag.core.modules.identity.service.AuthApplicationService.AuthenticatedUser;
import com.scigraphrag.core.modules.identity.service.AuthApplicationService.OtpChallenge;
import com.scigraphrag.core.modules.identity.service.AuthApplicationService.Session;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;

@Mapper(config = CoreMapperConfig.class)
public interface AuthMapper {
    @Mapping(target = "tokenType", constant = "Bearer")
    @Mapping(target = "expiresInSeconds", source = "accessExpiresInSeconds")
    @Mapping(target = "user", source = "user")
    TokenResponse toTokenResponse(Session session);

    @Mapping(target = "systemRole", source = "role")
    UserResponse toUserResponse(AuthenticatedUser user);

    @Mapping(target = "challengeId", source = "id")
    OtpChallengeResponse toOtpChallengeResponse(OtpChallenge challenge);
}
