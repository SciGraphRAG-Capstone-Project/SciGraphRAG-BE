package com.scigraphrag.core.modules.identity.mapper;

import com.scigraphrag.core.modules.identity.dto.response.TokenResponse;
import com.scigraphrag.core.modules.identity.jwt.AccessTokenIssuer.IssuedAccessToken;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;

@Mapper(componentModel = "spring")
public interface AuthMapper {
    @Mapping(target = "accessToken", source = "value")
    @Mapping(target = "expiresIn", source = "expiresInSeconds")
    TokenResponse toTokenResponse(IssuedAccessToken token);
}
