package net.wiringbits.actions.auth

import net.wiringbits.api.models.auth.{AuthenticatedSession, ExtendSession, GetSessions}
import net.wiringbits.repositories.SessionsRepository

import java.util.UUID
import javax.inject.Inject
import scala.concurrent.{ExecutionContext, Future}

class ManageSessionsAction @Inject() (sessionsRepository: SessionsRepository)(implicit ec: ExecutionContext) {

  // revokes only the session the request was made with, other devices stay signed in
  def logout(session: AuthenticatedSession): Future[Unit] = {
    sessionsRepository.delete(sessionId = session.sessionId, userId = session.userId).map(_ => ())
  }

  def logoutOthers(session: AuthenticatedSession): Future[Unit] = {
    sessionsRepository.deleteOthers(userId = session.userId, keepSessionId = session.sessionId)
  }

  def extend(session: AuthenticatedSession): Future[ExtendSession.Response] = {
    sessionsRepository
      .extend(sessionId = session.sessionId, userId = session.userId)
      .map(expiresOn => ExtendSession.Response(expiresOn = expiresOn))
  }

  def list(session: AuthenticatedSession): Future[GetSessions.Response] = {
    sessionsRepository.list(session.userId).map { sessions =>
      val data = sessions.map { s =>
        GetSessions.Session(
          id = s.id,
          startedAt = s.startedAt,
          lastSeenAt = s.lastSeenAt,
          expiresOn = s.expiresOn,
          current = s.id == session.sessionId
        )
      }
      GetSessions.Response(data)
    }
  }

  // the current session is ended through logout so the cookie gets cleared too
  def revoke(session: AuthenticatedSession, sessionId: UUID): Future[Unit] = {
    if (sessionId == session.sessionId)
      Future.failed(new RuntimeException("Use logout to end the current session"))
    else
      sessionsRepository.delete(sessionId = sessionId, userId = session.userId).map { deleted =>
        if (deleted == 0) throw new RuntimeException("The session doesn't exist")
      }
  }
}
