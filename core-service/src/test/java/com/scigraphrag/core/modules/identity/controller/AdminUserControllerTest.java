package com.scigraphrag.core.modules.identity.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.scigraphrag.core.modules.identity.dto.response.PageMetadataResponse;
import com.scigraphrag.core.modules.identity.dto.response.UserPageResponse;
import com.scigraphrag.core.modules.identity.dto.response.UserResponse;
import com.scigraphrag.core.modules.identity.enums.UserStatus;
import com.scigraphrag.core.modules.identity.mapper.AuthMapper;
import com.scigraphrag.core.modules.identity.service.AuthApplicationService;
import com.scigraphrag.core.modules.identity.service.UserAdministrationService;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class AdminUserControllerTest {

    @Test
    void listsUsersUsingApprovedAdminContract() {
        UserAdministrationService service = mock(UserAdministrationService.class);
        AuthMapper mapper = mock(AuthMapper.class);
        AdminUserController controller = new AdminUserController(service, mapper);
        UUID actorId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        Instant now = Instant.parse("2026-11-10T00:00:00Z");
        AuthApplicationService.AuthenticatedUser user =
                new AuthApplicationService.AuthenticatedUser(
                        userId,
                        "researcher@example.com",
                        "Researcher",
                        "RESEARCHER",
                        "ACTIVE",
                        0,
                        now,
                        now);
        UserAdministrationService.UserPage page =
                new UserAdministrationService.UserPage(
                        List.of(user),
                        new UserAdministrationService.PageView(0, 20, 1, 1, true, true));
        UserPageResponse response =
                new UserPageResponse(
                        List.of(
                                new UserResponse(
                                        userId,
                                        user.email(),
                                        user.displayName(),
                                        user.role(),
                                        user.status(),
                                        now,
                                        now)),
                        new PageMetadataResponse(0, 20, 1, 1, true, true));
        when(service.listUsers(actorId, 0, 20, UserStatus.ACTIVE)).thenReturn(page);
        when(mapper.toUserPageResponse(page)).thenReturn(response);

        var result = controller.listUsers(actorId, 0, 20, UserStatus.ACTIVE);

        assertThat(result.code()).isEqualTo(200);
        assertThat(result.data()).isEqualTo(response);
        verify(service).listUsers(actorId, 0, 20, UserStatus.ACTIVE);
    }
}
