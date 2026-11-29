package net.wiringbits.repositories

import net.wiringbits.config.SessionsConfig
import net.wiringbits.executors.DatabaseExecutionContext
import net.wiringbits.repositories.daos.SessionsDAO
import net.wiringbits.repositories.models.Session
import play.api.db.Database

import java.time.{Clock, Instant}
import java.util.UUID
import javax.inject.Inject
import scala.concurrent.Future
import scala.jdk.DurationConverters.*

class SessionsRepository @Inject() (database: Database, config: SessionsConfig)(implicit
    ec: DatabaseExecutionContext,
    clock: Clock
) {

  private val idleTimeout = config.idleTimeout.toJava
  private val extendEvery = config.extendEvery.toJava
  private val maxAge = config.maxAge.toJava

  // Idle expiry from now, capped by the absolute max age counted from the session start
  private def expiryAt(now: Instant, startedAt: Instant): Instant = {
    val idle = now.plus(idleTimeout)
    val absolute = startedAt.plus(maxAge)
    if (idle.isBefore(absolute)) idle else absolute
  }

  private def isLive(session: Session, now: Instant): Boolean =
    now.isBefore(session.expiresOn) && now.isBefore(session.startedAt.plus(maxAge))

  def create(id: UUID, userId: UUID, tokenHash: String): Future[Session] = Future {
    database.withTransaction { implicit conn =>
      val now = clock.instant()
      SessionsDAO.deleteExpired(now)
      val session = Session(
        id = id,
        userId = userId,
        tokenHash = tokenHash,
        startedAt = now,
        expiresOn = expiryAt(now = now, startedAt = now),
        lastSeenAt = now
      )
      SessionsDAO.create(session)
      session
    }
  }

  def findValid(tokenHash: String): Future[Option[Session]] = Future {
    database.withTransaction { implicit conn =>
      val now = clock.instant()
      SessionsDAO.findByTokenHash(tokenHash).flatMap { session =>
        if (isLive(session, now)) Some(session)
        else {
          val _ = SessionsDAO.delete(sessionId = session.id, userId = session.userId)
          None
        }
      }
    }
  }

  def extend(sessionId: UUID, userId: UUID): Future[Instant] = Future {
    database.withTransaction { implicit conn =>
      val now = clock.instant()
      val session = SessionsDAO
        .findForUpdate(sessionId = sessionId, userId = userId)
        .filter(isLive(_, now))
        .getOrElse(throw new RuntimeException("The session doesn't exist"))

      if (!session.lastSeenAt.isAfter(now.minus(extendEvery))) {
        val expiresOn = expiryAt(now = now, startedAt = session.startedAt)
        SessionsDAO.updateExpiry(sessionId = sessionId, userId = userId, expiresOn = expiresOn, lastSeenAt = now)
        expiresOn
      } else session.expiresOn
    }
  }

  def list(userId: UUID): Future[List[Session]] = Future {
    database.withConnection { implicit conn =>
      val now = clock.instant()
      SessionsDAO.listLive(userId, now = now, startedAfter = now.minus(maxAge))
    }
  }

  def delete(sessionId: UUID, userId: UUID): Future[Int] = Future {
    database.withConnection { implicit conn =>
      SessionsDAO.delete(sessionId = sessionId, userId = userId)
    }
  }

  def deleteOthers(userId: UUID, keepSessionId: UUID): Future[Unit] = Future {
    database.withConnection { implicit conn =>
      SessionsDAO.deleteOthers(userId = userId, keepSessionId = keepSessionId)
    }
  }

  def deleteAll(userId: UUID): Future[Unit] = Future {
    database.withConnection { implicit conn =>
      SessionsDAO.deleteAll(userId)
    }
  }
}
