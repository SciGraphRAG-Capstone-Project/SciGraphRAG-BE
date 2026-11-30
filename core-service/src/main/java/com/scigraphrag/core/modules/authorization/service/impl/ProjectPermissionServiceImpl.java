package com.scigraphrag.core.modules.authorization.service.impl;

import com.scigraphrag.core.common.api.ErrorCode;
import com.scigraphrag.core.common.exception.ApiException;
import com.scigraphrag.core.modules.authorization.entity.PermissionEntity;
import com.scigraphrag.core.modules.authorization.entity.ProjectMemberPermissionOverrideEntity;
import com.scigraphrag.core.modules.authorization.enums.PermissionEffect;
import com.scigraphrag.core.modules.authorization.enums.ProjectPermissionCode;
import com.scigraphrag.core.modules.authorization.repository.*;
import com.scigraphrag.core.modules.authorization.service.ProjectPermissionService;
import com.scigraphrag.core.modules.project.enums.ProjectRole;
import java.time.Instant;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class ProjectPermissionServiceImpl implements ProjectPermissionService {
    private final PermissionJpaRepository permissions;
    private final ProjectRolePermissionJpaRepository defaults;
    private final ProjectMemberPermissionOverrideJpaRepository overrides;

    @Override
    @Transactional(readOnly = true)
    public List<String> resolve(UUID memberId, ProjectRole role) {
        Map<UUID, PermissionEntity> active =
                permissions.findAllByActiveTrueOrderByCodeAsc().stream()
                        .collect(Collectors.toMap(PermissionEntity::getId, Function.identity()));
        if (role == ProjectRole.OWNER) {
            return active.values().stream().map(PermissionEntity::getCode).sorted().toList();
        }
        Map<UUID, PermissionEffect> effects = new HashMap<>();
        defaults.findAllByRole(role)
                .forEach(value -> effects.put(value.getPermissionId(), value.getEffect()));
        overrides
                .findAllByProjectMemberId(memberId)
                .forEach(
                        value -> {
                            PermissionEntity permission = active.get(value.getPermissionId());
                            if (permission != null && permission.isCustomizable()) {
                                effects.put(value.getPermissionId(), value.getEffect());
                            }
                        });
        return effects.entrySet().stream()
                .filter(entry -> entry.getValue() == PermissionEffect.ALLOW)
                .map(Map.Entry::getKey)
                .map(active::get)
                .filter(Objects::nonNull)
                .map(PermissionEntity::getCode)
                .sorted()
                .toList();
    }

    @Override
    public boolean allows(UUID memberId, ProjectRole role, ProjectPermissionCode permissionCode) {
        return resolve(memberId, role).contains(permissionCode.code());
    }

    @Override
    @Transactional(readOnly = true)
    public void validateOverrides(List<OverrideDraft> requested) {
        if (requested == null || requested.isEmpty()) return;
        Set<String> codes =
                requested.stream().map(OverrideDraft::permissionCode).collect(Collectors.toSet());
        if (codes.size() != requested.size()
                || permissions.findAllByCodeInAndActiveTrue(codes).size() != codes.size()
                || permissions.findAllByCodeInAndActiveTrue(codes).stream()
                        .anyMatch(value -> !value.isCustomizable())) {
            throw new ApiException(
                    HttpStatus.UNPROCESSABLE_ENTITY,
                    ErrorCode.VALIDATION_ERROR,
                    "Permission overrides must contain unique active customizable permission codes");
        }
    }

    @Override
    @Transactional
    public void applyInitialOverrides(
            UUID memberId, UUID grantedByMemberId, List<OverrideDraft> requested, Instant now) {
        validateOverrides(requested);
        if (requested == null || requested.isEmpty()) return;
        Map<String, PermissionEntity> byCode =
                permissions
                        .findAllByCodeInAndActiveTrue(
                                requested.stream().map(OverrideDraft::permissionCode).toList())
                        .stream()
                        .collect(Collectors.toMap(PermissionEntity::getCode, Function.identity()));
        overrides.saveAll(
                requested.stream()
                        .map(
                                value ->
                                        new ProjectMemberPermissionOverrideEntity(
                                                memberId,
                                                byCode.get(value.permissionCode()).getId(),
                                                value.effect(),
                                                value.reason() == null ? "" : value.reason().trim(),
                                                grantedByMemberId,
                                                now))
                        .toList());
    }

    @Override
    @Transactional
    public void clearOverrides(UUID memberId) {
        overrides.deleteAllByProjectMemberId(memberId);
    }

    @Override
    @Transactional
    public void replaceOverrides(
            UUID memberId, UUID grantedByMemberId, List<OverrideDraft> requested, Instant now) {
        validateOverrides(requested);
        clearOverrides(memberId);
        applyInitialOverrides(memberId, grantedByMemberId, requested, now);
    }

    @Override
    @Transactional(readOnly = true)
    public List<OverrideView> overrides(UUID memberId) {
        Map<UUID, String> codes =
                permissions.findAllByOrderByCodeAsc().stream()
                        .filter(PermissionEntity::isCustomizable)
                        .collect(
                                Collectors.toMap(
                                        PermissionEntity::getId, PermissionEntity::getCode));
        return overrides.findAllByProjectMemberId(memberId).stream()
                .map(
                        value ->
                                new OverrideView(
                                        codes.get(value.getPermissionId()),
                                        value.getEffect(),
                                        value.getReason(),
                                        value.getCreatedAt()))
                .filter(value -> value.permissionCode() != null)
                .sorted(Comparator.comparing(OverrideView::permissionCode))
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<PermissionDefinitionView> catalog() {
        Map<ProjectRole, Map<UUID, PermissionEffect>> roleDefaults =
                new EnumMap<>(ProjectRole.class);
        for (ProjectRole role : ProjectRole.values()) roleDefaults.put(role, new HashMap<>());
        defaults.findAll()
                .forEach(
                        value ->
                                roleDefaults
                                        .get(value.getRole())
                                        .put(value.getPermissionId(), value.getEffect()));
        return permissions.findAllByOrderByCodeAsc().stream()
                .map(
                        value ->
                                new PermissionDefinitionView(
                                        value.getCode(),
                                        value.getName(),
                                        value.getDescription(),
                                        value.getResourceScope(),
                                        value.isActive(),
                                        value.isProtectedPermission(),
                                        value.isCustomizable(),
                                        PermissionEffect.ALLOW,
                                        roleDefaults
                                                .get(ProjectRole.RESEARCHER)
                                                .getOrDefault(value.getId(), PermissionEffect.DENY),
                                        roleDefaults
                                                .get(ProjectRole.CURATOR)
                                                .getOrDefault(
                                                        value.getId(), PermissionEffect.DENY)))
                .toList();
    }
}
