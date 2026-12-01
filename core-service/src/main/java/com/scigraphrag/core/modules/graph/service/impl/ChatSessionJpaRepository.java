package com.scigraphrag.core.modules.graph.service.impl;

import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
@RequiredArgsConstructor
public class ChatSessionJpaRepository {
    private final EntityManager em;

    @Transactional
    public Session create(
            UUID id,
            UUID projectId,
            UUID buildId,
            UUID memberId,
            String title,
            UUID forkedFrom,
            Instant now) {
        em.createNativeQuery(
                        "INSERT INTO llm_chat_sessions (id, project_id, build_id, "
                                + "created_by_member_id, title, status, forked_from_session_id, "
                                + "created_at, updated_at) VALUES (:id, :projectId, :buildId, "
                                + ":memberId, :title, 'ACTIVE', :forkedFrom, :now, :now)")
                .setParameter("id", id)
                .setParameter("projectId", projectId)
                .setParameter("buildId", buildId)
                .setParameter("memberId", memberId)
                .setParameter("title", title)
                .setParameter("forkedFrom", forkedFrom)
                .setParameter("now", now)
                .executeUpdate();
        return get(projectId, memberId, id);
    }

    @Transactional(readOnly = true)
    public List<Session> list(UUID projectId, UUID memberId) {
        return em
                .createNativeQuery(
                        SESSION_FIELDS
                                + "WHERE s.project_id=:projectId AND s.created_by_member_id=:memberId "
                                + "ORDER BY s.updated_at DESC, s.id DESC")
                .setParameter("projectId", projectId)
                .setParameter("memberId", memberId)
                .setMaxResults(100)
                .getResultList()
                .stream()
                .map(row -> mapSession((Object[]) row))
                .toList();
    }

    @Transactional(readOnly = true)
    public Session get(UUID projectId, UUID memberId, UUID sessionId) {
        List<?> rows =
                em.createNativeQuery(
                                SESSION_FIELDS
                                        + "WHERE s.project_id=:projectId "
                                        + "AND s.created_by_member_id=:memberId AND s.id=:sessionId")
                        .setParameter("projectId", projectId)
                        .setParameter("memberId", memberId)
                        .setParameter("sessionId", sessionId)
                        .getResultList();
        return rows.isEmpty() ? null : mapSession((Object[]) rows.getFirst());
    }

    @Transactional(readOnly = true)
    public List<Message> messages(UUID sessionId) {
        return em
                .createNativeQuery(
                        "SELECT m.id, m.sequence_number, m.role, m.content, "
                                + "m.research_result_id, r.payload_json, m.created_at "
                                + "FROM llm_chat_messages m LEFT JOIN research_result_snapshots r "
                                + "ON r.id=m.research_result_id WHERE m.session_id=:sessionId "
                                + "ORDER BY m.sequence_number")
                .setParameter("sessionId", sessionId)
                .getResultList()
                .stream()
                .map(row -> mapMessage((Object[]) row))
                .toList();
    }

    @Transactional
    public Message reserveUserMessage(UUID sessionId, String content, Instant now) {
        Object[] state =
                (Object[])
                        em.createNativeQuery(
                                        "SELECT busy, status FROM llm_chat_sessions WHERE id=:id FOR UPDATE")
                                .setParameter("id", sessionId)
                                .getSingleResult();
        if ((Boolean) state[0]) throw new IllegalStateException("SESSION_BUSY");
        if (!"ACTIVE".equals(state[1])) throw new IllegalStateException("SESSION_ARCHIVED");
        int sequence = nextSequence(sessionId);
        UUID id = UUID.randomUUID();
        em.createNativeQuery(
                        "INSERT INTO llm_chat_messages (id, session_id, sequence_number, role, "
                                + "content, created_at) VALUES (:id, :sessionId, :sequence, "
                                + "'USER', :content, :now)")
                .setParameter("id", id)
                .setParameter("sessionId", sessionId)
                .setParameter("sequence", sequence)
                .setParameter("content", content)
                .setParameter("now", now)
                .executeUpdate();
        em.createNativeQuery("UPDATE llm_chat_sessions SET busy=true, updated_at=:now WHERE id=:id")
                .setParameter("now", now)
                .setParameter("id", sessionId)
                .executeUpdate();
        return new Message(id, sequence, "USER", content, null, null, now);
    }

    @Transactional
    public void completeAssistant(
            UUID sessionId, String content, UUID resultId, String autoTitle, Instant now) {
        int sequence = nextSequence(sessionId);
        em.createNativeQuery(
                        "INSERT INTO llm_chat_messages (id, session_id, sequence_number, role, "
                                + "content, research_result_id, created_at) VALUES (:id, :sessionId, "
                                + ":sequence, 'ASSISTANT', :content, :resultId, :now)")
                .setParameter("id", UUID.randomUUID())
                .setParameter("sessionId", sessionId)
                .setParameter("sequence", sequence)
                .setParameter("content", content)
                .setParameter("resultId", resultId)
                .setParameter("now", now)
                .executeUpdate();
        em.createNativeQuery(
                        "UPDATE llm_chat_sessions SET busy=false, updated_at=:now, "
                                + "title=CASE WHEN title='New research chat' THEN :title ELSE title END "
                                + "WHERE id=:id")
                .setParameter("now", now)
                .setParameter("title", autoTitle)
                .setParameter("id", sessionId)
                .executeUpdate();
    }

    @Transactional
    public void release(UUID sessionId, UUID pendingMessageId, Instant now) {
        em.createNativeQuery(
                        "DELETE FROM llm_chat_messages WHERE id=:messageId AND session_id=:sessionId "
                                + "AND role='USER' AND NOT EXISTS (SELECT 1 FROM llm_chat_messages "
                                + "WHERE session_id=:sessionId AND sequence_number > "
                                + "(SELECT sequence_number FROM llm_chat_messages WHERE id=:messageId))")
                .setParameter("messageId", pendingMessageId)
                .setParameter("sessionId", sessionId)
                .executeUpdate();
        em.createNativeQuery(
                        "UPDATE llm_chat_sessions SET busy=false, updated_at=:now WHERE id=:id")
                .setParameter("now", now)
                .setParameter("id", sessionId)
                .executeUpdate();
    }

    @Transactional
    public Session update(
            UUID projectId,
            UUID memberId,
            UUID sessionId,
            String title,
            String status,
            Instant now) {
        em.createNativeQuery(
                        "UPDATE llm_chat_sessions SET title=coalesce(:title, title), "
                                + "status=coalesce(:status, status), updated_at=:now "
                                + "WHERE project_id=:projectId AND created_by_member_id=:memberId "
                                + "AND id=:sessionId")
                .setParameter("title", title)
                .setParameter("status", status)
                .setParameter("now", now)
                .setParameter("projectId", projectId)
                .setParameter("memberId", memberId)
                .setParameter("sessionId", sessionId)
                .executeUpdate();
        return get(projectId, memberId, sessionId);
    }

    private int nextSequence(UUID sessionId) {
        return ((Number)
                        em.createNativeQuery(
                                        "SELECT coalesce(max(sequence_number), 0) + 1 "
                                                + "FROM llm_chat_messages WHERE session_id=:id")
                                .setParameter("id", sessionId)
                                .getSingleResult())
                .intValue();
    }

    private static Session mapSession(Object[] row) {
        return new Session(
                (UUID) row[0],
                (UUID) row[1],
                (UUID) row[2],
                ((Number) row[3]).intValue(),
                (String) row[4],
                (String) row[5],
                (UUID) row[6],
                (Boolean) row[7],
                ((Number) row[8]).intValue(),
                toInstant(row[9]),
                toInstant(row[10]));
    }

    private static Message mapMessage(Object[] row) {
        return new Message(
                (UUID) row[0],
                ((Number) row[1]).intValue(),
                (String) row[2],
                (String) row[3],
                (UUID) row[4],
                row[5] == null ? null : row[5].toString(),
                toInstant(row[6]));
    }

    private static Instant toInstant(Object value) {
        return value instanceof Instant instant ? instant : ((OffsetDateTime) value).toInstant();
    }

    private static final String SESSION_FIELDS =
            "SELECT s.id, s.project_id, s.build_id, b.build_number, s.title, s.status, "
                    + "s.forked_from_session_id, s.busy, "
                    + "((SELECT count(*) FROM llm_chat_messages m WHERE m.session_id=s.id) + "
                    + "(SELECT count(*) FROM llm_chat_messages inherited "
                    + "WHERE inherited.session_id=s.forked_from_session_id)), "
                    + "s.created_at, s.updated_at FROM llm_chat_sessions s "
                    + "JOIN graph_builds b ON b.project_id=s.project_id AND b.id=s.build_id ";

    public record Session(
            UUID id,
            UUID projectId,
            UUID buildId,
            int buildNumber,
            String title,
            String status,
            UUID forkedFromSessionId,
            boolean busy,
            int messageCount,
            Instant createdAt,
            Instant updatedAt) {}

    public record Message(
            UUID id,
            int sequence,
            String role,
            String content,
            UUID resultId,
            String resultPayload,
            Instant createdAt) {}
}
