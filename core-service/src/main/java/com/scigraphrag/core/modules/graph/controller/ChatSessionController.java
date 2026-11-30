package com.scigraphrag.core.modules.graph.controller;

import com.scigraphrag.core.common.api.ApiResponse;
import com.scigraphrag.core.common.web.CorrelationIdFilter;
import com.scigraphrag.core.common.web.CurrentUserId;
import com.scigraphrag.core.modules.graph.dto.request.CreateChatSessionRequest;
import com.scigraphrag.core.modules.graph.dto.request.SendChatMessageRequest;
import com.scigraphrag.core.modules.graph.dto.request.UpdateChatSessionRequest;
import com.scigraphrag.core.modules.graph.service.ChatSessionService;
import io.swagger.v3.oas.annotations.Parameter;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Validated
@RequiredArgsConstructor
public class ChatSessionController {
    private final ChatSessionService service;

    @GetMapping("/api/v1/projects/{projectId}/chat-sessions")
    public ApiResponse<List<ChatSessionService.SessionView>> list(
            @Parameter(hidden = true) @CurrentUserId UUID actorId, @PathVariable UUID projectId) {
        return ApiResponse.of(200, "Chat sessions retrieved", service.list(actorId, projectId));
    }

    @PostMapping("/api/v1/projects/{projectId}/chat-sessions")
    @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse<ChatSessionService.SessionView> create(
            @Parameter(hidden = true) @CurrentUserId UUID actorId,
            @PathVariable UUID projectId,
            @Valid @RequestBody CreateChatSessionRequest request) {
        return ApiResponse.of(
                201, "Chat session created", service.create(actorId, projectId, request));
    }

    @GetMapping("/api/v1/projects/{projectId}/chat-sessions/{sessionId}")
    public ApiResponse<ChatSessionService.SessionView> get(
            @Parameter(hidden = true) @CurrentUserId UUID actorId,
            @PathVariable UUID projectId,
            @PathVariable UUID sessionId) {
        return ApiResponse.of(
                200, "Chat session retrieved", service.get(actorId, projectId, sessionId));
    }

    @PatchMapping("/api/v1/projects/{projectId}/chat-sessions/{sessionId}")
    public ApiResponse<ChatSessionService.SessionView> update(
            @Parameter(hidden = true) @CurrentUserId UUID actorId,
            @PathVariable UUID projectId,
            @PathVariable UUID sessionId,
            @Valid @RequestBody UpdateChatSessionRequest request) {
        return ApiResponse.of(
                200,
                "Chat session updated",
                service.update(actorId, projectId, sessionId, request));
    }

    @PostMapping("/api/v1/projects/{projectId}/chat-sessions/{sessionId}/fork")
    @ResponseStatus(HttpStatus.CREATED)
    public ApiResponse<ChatSessionService.SessionView> fork(
            @Parameter(hidden = true) @CurrentUserId UUID actorId,
            @PathVariable UUID projectId,
            @PathVariable UUID sessionId) {
        return ApiResponse.of(
                201, "Chat session forked", service.fork(actorId, projectId, sessionId));
    }

    @PostMapping("/api/v1/projects/{projectId}/chat-sessions/{sessionId}/messages")
    public ApiResponse<ChatSessionService.SessionView> send(
            @Parameter(hidden = true) @CurrentUserId UUID actorId,
            @RequestAttribute(CorrelationIdFilter.CORRELATION_ID_ATTRIBUTE) UUID correlationId,
            @PathVariable UUID projectId,
            @PathVariable UUID sessionId,
            @RequestHeader("Idempotency-Key")
                    @Size(min = 8, max = 128) @Pattern(regexp = "^[A-Za-z0-9._:-]+$") String key,
            @Valid @RequestBody SendChatMessageRequest request) {
        return ApiResponse.of(
                200,
                "Chat message completed",
                service.send(actorId, projectId, correlationId, sessionId, key, request));
    }
}
