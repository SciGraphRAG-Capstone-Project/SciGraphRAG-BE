package com.scigraphrag.core.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

import com.scigraphrag.core.common.web.CurrentUserId;
import java.lang.reflect.Method;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.core.MethodParameter;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.context.request.NativeWebRequest;

class CurrentUserIdArgumentResolverTest {
    private final CurrentUserIdArgumentResolver resolver = new CurrentUserIdArgumentResolver();

    @Test
    void resolvesAuthenticatedJwtSubject() throws Exception {
        UUID userId = UUID.randomUUID();
        MethodParameter parameter = parameter("annotated", UUID.class);
        NativeWebRequest request = mock(NativeWebRequest.class);
        Jwt jwt =
                new Jwt(
                        "token",
                        Instant.now(),
                        Instant.now().plusSeconds(60),
                        Map.of("alg", "none"),
                        Map.of("sub", userId.toString()));
        when(request.getUserPrincipal()).thenReturn(new JwtAuthenticationToken(jwt));

        assertThat(resolver.supportsParameter(parameter)).isTrue();
        assertThat(resolver.resolveArgument(parameter, null, request, null)).isEqualTo(userId);
    }

    @Test
    void rejectsUnsupportedParameterAndMissingJwt() throws Exception {
        assertThat(resolver.supportsParameter(parameter("plain", UUID.class))).isFalse();
        assertThat(resolver.supportsParameter(parameter("annotatedText", String.class))).isFalse();
        NativeWebRequest request = mock(NativeWebRequest.class);
        assertThatThrownBy(
                        () ->
                                resolver.resolveArgument(
                                        parameter("annotated", UUID.class), null, request, null))
                .isInstanceOf(IllegalStateException.class);
    }

    private MethodParameter parameter(String name, Class<?> type) throws Exception {
        Method method = Fixture.class.getDeclaredMethod(name, type);
        return new MethodParameter(method, 0);
    }

    private static final class Fixture {
        void annotated(@CurrentUserId UUID value) {}

        void plain(UUID value) {}

        void annotatedText(@CurrentUserId String value) {}
    }
}
