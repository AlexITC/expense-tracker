package net.wiringbits.repositories.daos

import net.wiringbits.repositories.models.Session

import anorm.SqlStringInterpolation
import java.sql.Connection
import java.time.Instant
import java.util.UUID

object SessionsDAO {

  def create(session: Session)(implicit conn: Connection): Unit = {
    val _ = SQL"""
        INSERT INTO sessions (id, user_id, token_hash, started_at, expires_on, last_seen_at)
        VALUES (
          ${session.id.toString}::UUID,
          ${session.userId.toString}::UUID,
          ${session.tokenHash},
          ${session.startedAt},
          ${session.expiresOn},
          ${session.lastSeenAt}
        )
        """.execute()
  }

  def findByTokenHash(tokenHash: String)(implicit conn: Connection): Option[Session] = {
    SQL"""
        SELECT id, user_id, token_hash, started_at, expires_on, last_seen_at
        FROM sessions
        WHERE token_hash = $tokenHash
        """.as(sessionParser.singleOpt)
  }

  def findForUpdate(sessionId: UUID, userId: UUID)(implicit conn: Connection): Option[Session] = {
    SQL"""
        SELECT id, user_id, token_hash, started_at, expires_on, last_seen_at
        FROM sessions
        WHERE id = ${sessionId.toString}::UUID
          AND user_id = ${userId.toString}::UUID
        FOR UPDATE
        """.as(sessionParser.singleOpt)
  }

  def listLive(userId: UUID, now: Instant, startedAfter: Instant)(implicit conn: Connection): List[Session] = {
    SQL"""
        SELECT id, user_id, token_hash, started_at, expires_on, last_seen_at
        FROM sessions
        WHERE user_id = ${userId.toString}::UUID
          AND expires_on > $now
          AND started_at > $startedAfter
        ORDER BY started_at DESC, id
        """.as(sessionParser.*)
  }

  def updateExpiry(sessionId: UUID, userId: UUID, expiresOn: Instant, lastSeenAt: Instant)(implicit
      conn: Connection
  ): Unit = {
    val _ = SQL"""
        UPDATE sessions
        SET expires_on = $expiresOn, last_seen_at = $lastSeenAt
        WHERE id = ${sessionId.toString}::UUID
          AND user_id = ${userId.toString}::UUID
        """.executeUpdate()
  }

  def delete(sessionId: UUID, userId: UUID)(implicit conn: Connection): Int = {
    SQL"""
        DELETE FROM sessions
        WHERE id = ${sessionId.toString}::UUID
          AND user_id = ${userId.toString}::UUID
        """.executeUpdate()
  }

  def deleteOthers(userId: UUID, keepSessionId: UUID)(implicit conn: Connection): Unit = {
    val _ = SQL"""
        DELETE FROM sessions
        WHERE user_id = ${userId.toString}::UUID
          AND id <> ${keepSessionId.toString}::UUID
        """.executeUpdate()
  }

  def deleteAll(userId: UUID)(implicit conn: Connection): Unit = {
    val _ = SQL"""
        DELETE FROM sessions
        WHERE user_id = ${userId.toString}::UUID
        """.executeUpdate()
  }

  // Global cleanup across every user, it only removes rows that can never authenticate again
  def deleteExpired(now: Instant)(implicit conn: Connection): Unit = {
    val _ = SQL"""
        DELETE FROM sessions
        WHERE expires_on <= $now
        """.executeUpdate()
  }
}
