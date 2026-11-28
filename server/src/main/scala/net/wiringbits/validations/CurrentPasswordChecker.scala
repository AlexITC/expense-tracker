package net.wiringbits.validations

import net.wiringbits.common.models.Password
import net.wiringbits.models.RateLimitKey
import net.wiringbits.repositories.UsersRepository
import net.wiringbits.repositories.models.User
import net.wiringbits.util.{PasswordHasher, RateLimiter}

import java.util.UUID
import javax.inject.Inject
import scala.concurrent.{ExecutionContext, Future}

/** Confirms the current password of an already authenticated user before a sensitive action, throttled per user so a
  * stolen session can't be used to brute-force it.
  */
class CurrentPasswordChecker @Inject() (
    usersRepository: UsersRepository,
    passwordHasher: PasswordHasher,
    rateLimiter: RateLimiter
)(implicit ec: ExecutionContext) {

  private val attemptsPerMinute = 5

  def apply(userId: UUID, password: Password): Future[User] = {
    for {
      granted <- rateLimiter.tryAcquire(RateLimitKey.PasswordCheck, userId.toString, attemptsPerMinute)
      _ = if (!granted) throw new RuntimeException("Too many password attempts, try again in a minute")
      maybe <- usersRepository.find(userId)
      hashedPassword <- usersRepository.findHashedPassword(userId)
    } yield maybe
      .filter(_ =>
        hashedPassword.exists(hashed => passwordHasher.check(password = password.string, hashedPassword = hashed))
      )
      .getOrElse(throw new RuntimeException("The given email/password doesn't match"))
  }
}
