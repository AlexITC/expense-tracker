package net.wiringbits.actions.users

import com.github.f4b6a3.uuid.UuidCreator
import net.wiringbits.api.models.users.CreateMcpToken
import net.wiringbits.common.models.McpApiToken
import net.wiringbits.util.McpTokenHasher
import net.wiringbits.repositories.{McpRepository, UsersRepository}
import net.wiringbits.validations.CurrentPasswordChecker
import net.wiringbits.util.EmailMessage

import java.security.SecureRandom
import java.time.Clock
import java.util.HexFormat
import java.util.UUID
import javax.inject.Inject
import scala.concurrent.{ExecutionContext, Future}

class CreateMcpTokenAction @Inject() (
    mcpRepository: McpRepository,
    usersRepository: UsersRepository,
    currentPasswordChecker: CurrentPasswordChecker,
    secureRandom: SecureRandom
)(implicit ec: ExecutionContext, clock: Clock) {

  def apply(userId: UUID, request: CreateMcpToken.Request): Future[CreateMcpToken.Response] = {
    for {
      user <- currentPasswordChecker(userId, request.password)
      response <- create(userId)
      _ <- usersRepository.sendEmail(userId, EmailMessage.mcpTokenCreated(user.name))
    } yield response
  }

  private def create(userId: UUID): Future[CreateMcpToken.Response] = {
    val bytes = new Array[Byte](16)
    secureRandom.nextBytes(bytes)
    val token = HexFormat.of().formatHex(bytes)
    val tokenHash = McpTokenHasher.hashHex(token)
    mcpRepository
      .create(id = UuidCreator.getTimeOrderedEpoch(), userId = userId, tokenHash, clock.instant())
      .map(_ => CreateMcpToken.Response(McpApiToken.trusted(token)))
  }
}
