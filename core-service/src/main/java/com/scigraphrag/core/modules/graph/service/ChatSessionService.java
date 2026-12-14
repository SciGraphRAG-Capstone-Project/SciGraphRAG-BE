package com.scigraphrag.core.modules.graph.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.scigraphrag.core.common.api.ErrorCode;
import com.scigraphrag.core.common.exception.ApiException;
import com.scigraphrag.core.modules.authorization.enums.ProjectPermissionCode;
import com.scigraphrag.core.modules.graph.dto.request.CreateChatSessionRequest;
import com.scigraphrag.core.modules.graph.dto.request.GraphQaRequest;
import com.scigraphrag.core.modules.graph.dto.request.SendChatMessageRequest;
import com.scigraphrag.core.modules.graph.dto.request.UpdateChatSessionRequest;
import com.scigraphrag.core.modules.graph.service.impl.ChatSessionJpaRepository;
import com.scigraphrag.core.modules.paper.service.PaperLibraryService;
import com.scigraphrag.core.modules.project.service.ProjectService;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class ChatSessionService {
    private static final int MAX_CONTEXT_CHARS = 3600;
    private final GraphAccessService access;
    private final ChatSessionJpaRepository repository;
    private final ResearchResultService research;
    private final GraphBuildQueryService builds;
    private final PaperLibraryService papers;
    private final GraphProcessingInputRepository processing;
    private final ProjectService projects;
    private final ObjectMapper mapper;
    private final Clock clock;

    public SessionView create(UUID actorId, UUID projectId, CreateChatSessionRequest request) {
        var scope = access.require(actorId, projectId, ProjectPermissionCode.GRAPH_QA, false);
        String title = normalizedTitle(request.title());
        return view(
                repository.create(
                        UUID.randomUUID(),
                        projectId,
                        scope.buildId(),
                        scope.memberId(),
                        title,
                        null,
                        clock.instant()),
                scope.buildId(),
                List.of());
    }

    public List<SessionView> list(UUID actorId, UUID projectId) {
        var scope = access.require(actorId, projectId, ProjectPermissionCode.GRAPH_QA, false);
        return repository.list(projectId, scope.memberId()).stream()
                .map(session -> view(session, scope.buildId(), List.of()))
                .toList();
    }

    public SessionView get(UUID actorId, UUID projectId, UUID sessionId) {
        var scope = access.require(actorId, projectId, ProjectPermissionCode.GRAPH_QA, false);
        var session = require(projectId, scope.memberId(), sessionId);
        access.requireReadBuild(
                actorId, projectId, ProjectPermissionCode.GRAPH_QA, session.buildId());
        return view(session, scope.buildId(), conversationMessages(session));
    }

    public SessionView update(
            UUID actorId, UUID projectId, UUID sessionId, UpdateChatSessionRequest request) {
        var scope = access.require(actorId, projectId, ProjectPermissionCode.GRAPH_QA, false);
        require(projectId, scope.memberId(), sessionId);
        String title = request.title() == null ? null : request.title().trim();
        return view(
                repository.update(
                        projectId,
                        scope.memberId(),
                        sessionId,
                        title,
                        request.status(),
                        clock.instant()),
                scope.buildId(),
                conversationMessages(require(projectId, scope.memberId(), sessionId)));
    }

    public SessionView fork(UUID actorId, UUID projectId, UUID sessionId) {
        var scope = access.require(actorId, projectId, ProjectPermissionCode.GRAPH_QA, false);
        var source = require(projectId, scope.memberId(), sessionId);
        var created =
                repository.create(
                        UUID.randomUUID(),
                        projectId,
                        scope.buildId(),
                        scope.memberId(),
                        forkTitle(source.title()),
                        source.id(),
                        clock.instant());
        return view(created, scope.buildId(), conversationMessages(created));
    }

    public SessionView send(
            UUID actorId,
            UUID projectId,
            UUID correlationId,
            UUID sessionId,
            String idempotencyKey,
            SendChatMessageRequest request) {
        var scope = access.require(actorId, projectId, ProjectPermissionCode.GRAPH_QA, false);
        var session = require(projectId, scope.memberId(), sessionId);
        if (!scope.buildId().equals(session.buildId())) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    ErrorCode.BUILD_VERSION_CONFLICT,
                    "This chat belongs to an older graph build. Fork it to the active build to continue.");
        }
        if (!"ACTIVE".equals(session.status())) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    ErrorCode.INVALID_STATE_TRANSITION,
                    "Archived chat sessions are read-only");
        }
        String question = request.content().trim();
        ChatSessionJpaRepository.Message pendingMessage;
        try {
            pendingMessage = repository.reserveUserMessage(sessionId, question, clock.instant());
        } catch (IllegalStateException failure) {
            throw new ApiException(
                    HttpStatus.CONFLICT,
                    ErrorCode.INVALID_STATE_TRANSITION,
                    "Wait for the current answer to finish before sending another message");
        }
        try {
            String mode = request.effectiveMode();
            String contextualQuestion = contextualQuestion(session, question, mode);
            List<Map<String, Object>> conversationEvidence = conversationEvidence(session);
            Map<String, Object> projectContext =
                    "PROJECT".equals(mode)
                            ? projectContext(actorId, projectId, session.buildId())
                            : Map.of();
            JsonNode result =
                    research.ask(
                            actorId,
                            projectId,
                            correlationId,
                            idempotencyKey,
                            new GraphQaRequest(contextualQuestion, null, null),
                            conversationEvidence,
                            mode,
                            projectContext,
                            question);
            if (!scope.buildId().toString().equals(result.path("buildId").asText())) {
                throw new ApiException(
                        HttpStatus.CONFLICT,
                        ErrorCode.BUILD_VERSION_CONFLICT,
                        "The active graph changed while the answer was being generated");
            }
            String answer = answerText(result);
            repository.completeAssistant(
                    sessionId,
                    answer,
                    UUID.fromString(result.path("resultId").asText()),
                    shortTitle(question),
                    clock.instant());
            return view(
                    require(projectId, scope.memberId(), sessionId),
                    scope.buildId(),
                    conversationMessages(require(projectId, scope.memberId(), sessionId)));
        } catch (RuntimeException failure) {
            repository.release(sessionId, pendingMessage.id(), clock.instant());
            throw failure;
        }
    }

    private String contextualQuestion(
            ChatSessionJpaRepository.Session session, String currentQuestion, String mode) {
        List<ChatSessionJpaRepository.Message> history = new ArrayList<>();
        if (session.forkedFromSessionId() != null) {
            history.addAll(repository.messages(session.forkedFromSessionId()));
        }
        history.addAll(repository.messages(session.id()));
        if (!history.isEmpty() && history.getLast().role().equals("USER")) {
            history.removeLast();
        }
        StringBuilder context = new StringBuilder();
        for (int index = history.size() - 1; index >= 0; index--) {
            var message = history.get(index);
            String line = message.role() + ": " + message.content() + "\n";
            if (context.length() + line.length() > MAX_CONTEXT_CHARS) break;
            context.insert(0, line);
        }
        if (context.isEmpty()) return currentQuestion;
        return "Resolve pronouns and follow-up references from this prior exchange, but stay in "
                + ("PROJECT".equals(mode)
                        ? "Project information mode.\n\n"
                        : "eligible graph evidence mode.\n\n")
                + context
                + "CURRENT USER QUESTION: "
                + currentQuestion;
    }

    Map<String, Object> projectContext(UUID actorId, UUID projectId, UUID buildId) {
        var project = projects.getProject(actorId, projectId);
        var build = builds.get(actorId, projectId, buildId);
        Set<UUID> activePaperIds = new HashSet<>(build.paperIds());
        List<Map<String, Object>> sources = new ArrayList<>();
        int page = 0;
        PaperLibraryService.Page paperPage;
        do {
            paperPage =
                    papers.list(
                            actorId,
                            projectId,
                            page,
                            100,
                            new PaperLibraryService.Filter(
                                    null, null, null, null, null, "TITLE", "ASC"));
            for (var entry : paperPage.items()) {
                var paper = entry.paper();
                Map<String, Object> source = new LinkedHashMap<>();
                source.put("paperId", paper.id());
                source.put("title", paper.title());
                source.put("authors", paper.authors());
                source.put("publicationYear", paper.publicationYear());
                source.put("venue", paper.venue());
                source.put("abstract", paper.abstractText());
                source.put("doi", paper.doi());
                source.put("arxivId", paper.arxivId());
                source.put("sourceType", paper.sourceType());
                source.put("status", entry.status());
                source.put("inActiveBuild", activePaperIds.contains(paper.id()));
                source.put("metadata", entry.provenance().metadataSnapshot());
                var artifact = processing.latestLinked(projectId, paper.id());
                if (artifact != null) {
                    source.put("chunkArtifactKey", artifact.chunkObjectKey());
                    source.put("chunkArtifactSha256", artifact.chunkSha256());
                }
                sources.add(source);
            }
            page++;
        } while (page < paperPage.page().totalPages());
        Map<String, Object> context = new LinkedHashMap<>();
        context.put("projectName", project.name());
        context.put("projectDescription", project.description());
        context.put("buildNumber", build.buildNumber());
        context.put("buildStatus", build.status());
        context.put("buildCreatedAt", build.createdAt());
        context.put("buildCompletedAt", build.completedAt());
        context.put("paperCount", sources.size());
        context.put("activeBuildPaperCount", activePaperIds.size());
        context.put("papers", List.copyOf(sources));
        return context;
    }

    private List<Map<String, Object>> conversationEvidence(
            ChatSessionJpaRepository.Session session) {
        Map<String, Map<String, Object>> unique = new LinkedHashMap<>();
        for (var message : conversationMessages(session)) {
            if (message.resultPayload() == null) continue;
            try {
                JsonNode paths = mapper.readTree(message.resultPayload()).path("evidencePaths");
                if (!paths.isArray()) continue;
                for (JsonNode path : paths) {
                    if (!path.isObject() || !path.path("claimId").isTextual()) continue;
                    @SuppressWarnings("unchecked")
                    Map<String, Object> value = mapper.convertValue(path, Map.class);
                    unique.putIfAbsent(path.path("claimId").asText(), value);
                    if (unique.size() >= 20) return List.copyOf(unique.values());
                }
            } catch (JsonProcessingException failure) {
                throw new IllegalStateException("Stored chat evidence is invalid", failure);
            }
        }
        return List.copyOf(unique.values());
    }

    private List<ChatSessionJpaRepository.Message> conversationMessages(
            ChatSessionJpaRepository.Session session) {
        List<ChatSessionJpaRepository.Message> messages = new ArrayList<>();
        if (session.forkedFromSessionId() != null) {
            messages.addAll(repository.messages(session.forkedFromSessionId()));
        }
        messages.addAll(repository.messages(session.id()));
        return List.copyOf(messages);
    }

    private SessionView view(
            ChatSessionJpaRepository.Session session,
            UUID activeBuildId,
            List<ChatSessionJpaRepository.Message> messages) {
        int inheritedCount =
                session.forkedFromSessionId() == null
                        ? 0
                        : repository.messages(session.forkedFromSessionId()).size();
        List<MessageView> visibleMessages = new ArrayList<>();
        for (int index = 0; index < messages.size(); index++) {
            visibleMessages.add(messageView(messages.get(index), index < inheritedCount));
        }
        return new SessionView(
                session.id(),
                session.projectId(),
                session.buildId(),
                session.buildNumber(),
                session.title(),
                session.status(),
                session.forkedFromSessionId(),
                session.busy(),
                !session.buildId().equals(activeBuildId) || !"ACTIVE".equals(session.status()),
                messages.isEmpty() ? session.messageCount() : messages.size(),
                List.copyOf(visibleMessages),
                session.createdAt(),
                session.updatedAt());
    }

    private MessageView messageView(ChatSessionJpaRepository.Message message, boolean inherited) {
        Object result = null;
        if (message.resultPayload() != null) {
            try {
                result =
                        mapper.convertValue(mapper.readTree(message.resultPayload()), Object.class);
            } catch (JsonProcessingException failure) {
                throw new IllegalStateException("Stored chat result is invalid", failure);
            }
        }
        return new MessageView(
                message.id(),
                message.sequence(),
                message.role(),
                message.content(),
                message.resultId(),
                result,
                inherited,
                message.createdAt());
    }

    private ChatSessionJpaRepository.Session require(
            UUID projectId, UUID memberId, UUID sessionId) {
        var session = repository.get(projectId, memberId, sessionId);
        if (session == null) {
            throw new ApiException(
                    HttpStatus.NOT_FOUND,
                    ErrorCode.RESOURCE_NOT_FOUND,
                    "Chat session was not found");
        }
        return session;
    }

    private static String answerText(JsonNode result) {
        String answer = result.path("answer").asText("").trim();
        if (!answer.isEmpty()) return answer;
        if ("PROJECT".equals(result.path("mode").asText())) {
            return "I couldn't find that information in this Project's metadata or its active "
                    + "build. Try asking about the Project description, current build, or one of "
                    + "the papers listed in its library.";
        }
        return "I couldn't find enough directly supported evidence in the active graph to answer "
                + "this confidently. Try naming the specific methods, relation, or paper you want "
                + "to compare.";
    }

    private static String normalizedTitle(String value) {
        return value == null || value.isBlank() ? "New research chat" : value.trim();
    }

    private static String shortTitle(String value) {
        String trimmed = value.trim();
        return trimmed.length() <= 80 ? trimmed : trimmed.substring(0, 77) + "...";
    }

    private static String forkTitle(String value) {
        String title = value + " (fork)";
        return title.length() <= 300 ? title : title.substring(0, 300);
    }

    public record SessionView(
            UUID sessionId,
            UUID projectId,
            UUID buildId,
            int buildNumber,
            String title,
            String status,
            UUID forkedFromSessionId,
            boolean busy,
            boolean readOnly,
            int messageCount,
            List<MessageView> messages,
            Instant createdAt,
            Instant updatedAt) {}

    public record MessageView(
            UUID messageId,
            int sequence,
            String role,
            String content,
            UUID resultId,
            Object result,
            boolean inherited,
            Instant createdAt) {}
}
