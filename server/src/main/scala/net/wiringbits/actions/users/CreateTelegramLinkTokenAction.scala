package net.wiringbits.actions.users

import net.wiringbits.api.models.users.CreateTelegramLinkToken
import net.wiringbits.common.models.TelegramLinkToken
import net.wiringbits.repositories.{TelegramRepository, UsersRepository}
import net.wiringbits.validations.CurrentPasswordChecker
import net.wiringbits.util.EmailMessage

import java.security.{MessageDigest, SecureRandom}
import java.time.Clock
import java.time.temporal.ChronoUnit
import java.util.HexFormat
import java.util.UUID
import javax.inject.Inject
import scala.concurrent.{ExecutionContext, Future}

class CreateTelegramLinkTokenAction @Inject() (
    telegramRepository: TelegramRepository,
    usersRepository: UsersRepository,
    currentPasswordChecker: CurrentPasswordChecker,
    secureRandom: SecureRandom
)(implicit ec: ExecutionContext, clock: Clock) {

  def apply(userId: UUID, request: CreateTelegramLinkToken.Request): Future[CreateTelegramLinkToken.Response] = {
    for {
      user <- currentPasswordChecker(userId, request.password)
      response <- create(userId)
      _ <- usersRepository.sendEmail(userId, EmailMessage.telegramLinkTokenCreated(user.name))
    } yield response
  }

  private def create(userId: UUID): Future[CreateTelegramLinkToken.Response] = {
    val bytes = new Array[Byte](16)
    secureRandom.nextBytes(bytes)
    val token = HexFormat.of().formatHex(bytes)
    val tokenHash = hashHex(token)
    val expiresAt = clock.instant().plus(15, ChronoUnit.MINUTES)
    telegramRepository
      .createLinkToken(tokenHash, userId, expiresAt)
      .map(_ => CreateTelegramLinkToken.Response(TelegramLinkToken.trusted(token)))
  }

  private def hashHex(s: String): String =
    HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes("UTF-8")))
}
