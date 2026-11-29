package net.wiringbits.actions.auth

import net.wiringbits.api.models.auth.AuthenticatedSession
import net.wiringbits.repositories.SessionsRepository

import javax.inject.Inject
import scala.concurrent.{ExecutionContext, Future}

class ManageSessionsAction @Inject() (sessionsRepository: SessionsRepository)(implicit ec: ExecutionContext) {

  // revokes only the session the request was made with, other devices stay signed in
  def logout(session: AuthenticatedSession): Future[Unit] = {
    sessionsRepository.delete(sessionId = session.sessionId, userId = session.userId).map(_ => ())
  }
}
