package net.wiringbits.actions.auth

import net.wiringbits.api.models.auth.AuthenticatedSession
import net.wiringbits.repositories.SessionsRepository
import net.wiringbits.util.SessionTokens

import javax.inject.Inject
import scala.concurrent.{ExecutionContext, Future}

class ValidateSessionAction @Inject() (sessionsRepository: SessionsRepository)(implicit ec: ExecutionContext) {

  // resolves the cookie token to its live session, unknown, expired or revoked tokens are rejected
  def apply(token: String): Future[AuthenticatedSession] = {
    sessionsRepository.findValid(SessionTokens.hash(token)).map {
      case Some(session) => AuthenticatedSession(userId = session.userId, sessionId = session.id)
      case None => throw new RuntimeException("The session doesn't exist")
    }
  }
}
