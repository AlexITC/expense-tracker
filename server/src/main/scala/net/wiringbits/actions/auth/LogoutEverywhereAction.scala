package net.wiringbits.actions.auth

import net.wiringbits.repositories.{SessionsRepository, UsersRepository}
import net.wiringbits.util.EmailMessage

import java.util.UUID
import javax.inject.Inject
import scala.concurrent.{ExecutionContext, Future}

class LogoutEverywhereAction @Inject() (
    usersRepository: UsersRepository,
    sessionsRepository: SessionsRepository
)(implicit ec: ExecutionContext) {

  def apply(userId: UUID): Future[Unit] = {
    for {
      user <- usersRepository.find(userId)
      _ <- sessionsRepository.deleteAll(userId)
      _ <- user.fold(Future.unit)(u => usersRepository.sendEmail(userId, EmailMessage.logoutEverywhere(u.name)))
    } yield ()
  }
}
