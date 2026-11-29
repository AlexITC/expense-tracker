package net.wiringbits.services

import net.wiringbits.repositories.SessionsRepository
import net.wiringbits.util.SessionTokens

import java.util.UUID
import javax.inject.Inject
import scala.concurrent.{ExecutionContext, Future}

class SessionService @Inject() (sessionsRepository: SessionsRepository)(implicit ec: ExecutionContext) {

  // returns the raw token for the cookie, only its hash is stored
  def start(userId: UUID): Future[String] = {
    val token = SessionTokens.generate()
    sessionsRepository
      .create(id = UUID.randomUUID(), userId = userId, tokenHash = SessionTokens.hash(token))
      .map(_ => token)
  }
}
