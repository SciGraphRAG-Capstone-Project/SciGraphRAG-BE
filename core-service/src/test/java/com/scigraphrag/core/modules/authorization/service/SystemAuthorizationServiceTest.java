package com.scigraphrag.core.modules.authorization.service;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.scigraphrag.core.common.exception.ApiException;
import com.scigraphrag.core.modules.authorization.service.impl.SystemAuthorizationServiceImpl;
import com.scigraphrag.core.modules.identity.enums.UserStatus;
import com.scigraphrag.core.modules.identity.enums.UserSystemRole;
import com.scigraphrag.core.modules.identity.service.IdentityDirectoryService;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class SystemAuthorizationServiceTest {
    private final IdentityDirectoryService identities = mock(IdentityDirectoryService.class);
    private final SystemAuthorizationService service =
            new SystemAuthorizationServiceImpl(identities);

    @Test
    void allowsOnlyActiveAdministratorForSystemAdministration() {
        UUID adminId = UUID.randomUUID();
        when(identities.findById(adminId))
                .thenReturn(
                        Optional.of(
                                new IdentityDirectoryService.UserAccount(
                                        adminId,
                                        "admin@gmail.com",
                                        "Admin",
                                        UserStatus.ACTIVE,
                                        UserSystemRole.ADMIN)));

        assertThatCode(() -> service.requireAdministrator(adminId)).doesNotThrowAnyException();
    }

    @Test
    void deniesResearcherInactiveAdministratorAndUnknownAccount() {
        UUID researcherId = UUID.randomUUID();
        UUID inactiveAdminId = UUID.randomUUID();
        when(identities.findById(researcherId))
                .thenReturn(
                        Optional.of(
                                new IdentityDirectoryService.UserAccount(
                                        researcherId,
                                        "researcher@gmail.com",
                                        "Researcher",
                                        UserStatus.ACTIVE,
                                        UserSystemRole.RESEARCHER)));
        when(identities.findById(inactiveAdminId))
                .thenReturn(
                        Optional.of(
                                new IdentityDirectoryService.UserAccount(
                                        inactiveAdminId,
                                        "admin@gmail.com",
                                        "Admin",
                                        UserStatus.SUSPENDED,
                                        UserSystemRole.ADMIN)));

        assertThatThrownBy(() -> service.requireAdministrator(researcherId))
                .isInstanceOf(ApiException.class)
                .hasMessage("Active Administrator role is required");
        assertThatThrownBy(() -> service.requireAdministrator(inactiveAdminId))
                .isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> service.requireAdministrator(UUID.randomUUID()))
                .isInstanceOf(ApiException.class);
    }
}
