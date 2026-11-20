package com.scigraphrag.core.modules.identity.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

import com.scigraphrag.core.modules.identity.entity.UserEntity;
import com.scigraphrag.core.modules.identity.enums.UserStatus;
import com.scigraphrag.core.modules.identity.enums.UserSystemRole;
import com.scigraphrag.core.modules.identity.repository.UserJpaRepository;
import com.scigraphrag.core.modules.identity.service.impl.ProfileServiceImpl;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ProfileServiceTest {
    private final UUID id = UUID.randomUUID();
    private final Instant now = Instant.parse("2026-11-19T00:00:00Z");
    private final UserJpaRepository users = mock(UserJpaRepository.class);
    private final ProfileService service =
            new ProfileServiceImpl(users, Clock.fixed(now, ZoneOffset.UTC));

    @Test
    void readsAndUpdatesOwnProfile() {
        UserEntity user =
                UserEntity.create(
                        id,
                        "researcher@example.test",
                        "Old",
                        UserSystemRole.RESEARCHER,
                        UserStatus.ACTIVE,
                        now.minusSeconds(60));
        when(users.findById(id)).thenReturn(Optional.of(user));

        assertThat(service.getProfile(id).displayName()).isEqualTo("Old");
        var updated = service.updateProfile(id, " New ");
        assertThat(updated.displayName()).isEqualTo("New");
        assertThat(updated.updatedAt()).isEqualTo(now);
        assertThat(updated.email()).isEqualTo("researcher@example.test");
    }

    @Test
    void deniesSoftDeletedAccountAndInvalidName() {
        UserEntity user =
                UserEntity.create(
                        id,
                        "researcher@example.test",
                        "Old",
                        UserSystemRole.RESEARCHER,
                        UserStatus.ACTIVE,
                        now);
        when(users.findById(id)).thenReturn(Optional.of(user));
        assertThatThrownBy(() -> service.updateProfile(id, "   "))
                .hasMessageContaining("Display name");
        user.softDelete(now);
        assertThatThrownBy(() -> service.getProfile(id)).hasMessageContaining("denied");
    }

    @Test
    void deniesMissingOrSuspendedAccountAndOversizedDisplayName() {
        when(users.findById(id)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.getProfile(id)).hasMessageContaining("denied");

        UserEntity suspended =
                UserEntity.create(
                        id,
                        "researcher@example.test",
                        "Old",
                        UserSystemRole.RESEARCHER,
                        UserStatus.SUSPENDED,
                        now);
        when(users.findById(id)).thenReturn(Optional.of(suspended));
        assertThatThrownBy(() -> service.getProfile(id)).hasMessageContaining("denied");

        UserEntity active =
                UserEntity.create(
                        id,
                        "researcher@example.test",
                        "Old",
                        UserSystemRole.RESEARCHER,
                        UserStatus.ACTIVE,
                        now);
        when(users.findById(id)).thenReturn(Optional.of(active));
        assertThatThrownBy(() -> service.updateProfile(id, "x".repeat(101)))
                .hasMessageContaining("Display name");
        assertThatThrownBy(() -> service.updateProfile(id, null))
                .hasMessageContaining("Display name");
    }
}
