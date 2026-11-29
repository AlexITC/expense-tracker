package net.wiringbits.actions.users

import net.wiringbits.api.models.users.UpdatePassword
import net.wiringbits.repositories.UsersRepository
import net.wiringbits.services.SessionService
import net.wiringbits.validations.CurrentPasswordChecker
import net.wiringbits.util.PasswordHasher
import net.wiringbits.util.EmailMessage

import java.util.UUID
import javax.inject.Inject
import scala.concurrent.{ExecutionContext, Future}

class UpdatePasswordAction @Inject() (
    usersRepository: UsersRepository,
    passwordHasher: PasswordHasher,
    currentPasswordChecker: CurrentPasswordChecker,
    sessionService: SessionService
)(implicit ec: ExecutionContext) {

  // every existing session is revoked, returns the token of a fresh session for the device that changed it
  def apply(userId: UUID, request: UpdatePassword.Request): Future[String] = {
    for {
      user <- currentPasswordChecker(userId, request.oldPassword)
      newHashedPassword = passwordHasher.hash(request.newPassword.string)
      emailMessage = EmailMessage.updatePassword(user.name)
      _ <- usersRepository.updatePassword(userId, newHashedPassword, emailMessage)
      token <- sessionService.start(userId)
    } yield token
  }
}
