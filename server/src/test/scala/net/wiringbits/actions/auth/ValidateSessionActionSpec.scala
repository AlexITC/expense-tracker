package net.wiringbits.actions.auth

import net.wiringbits.api.models.auth.AuthenticatedSession
import net.wiringbits.core.{RepositoryComponents, RepositorySpec}
import net.wiringbits.services.SessionService
import net.wiringbits.util.SessionTokens
import org.scalatest.OptionValues.*
import org.scalatest.concurrent.ScalaFutures.*
import org.scalatest.matchers.must.Matchers.*
import utils.RepositoryUtils

class ValidateSessionActionSpec extends RepositorySpec with RepositoryUtils {

  private def newAction()(using repositories: RepositoryComponents): ValidateSessionAction =
    new ValidateSessionAction(repositories.sessions)(using executionContext)

  private def startSession(user: java.util.UUID)(using repositories: RepositoryComponents): String =
    new SessionService(repositories.sessions)(using executionContext).start(user).futureValue

  "apply" should {
    "resolve a live token to its user and session" in withRepositories() { implicit repositories =>
      val user = createUser().futureValue
      val token = startSession(user.id)
      val stored = repositories.sessions.findValid(SessionTokens.hash(token)).futureValue.value

      newAction().apply(token).futureValue must be(AuthenticatedSession(userId = user.id, sessionId = stored.id))
    }

    "reject an unknown token" in withRepositories() { implicit repositories =>
      val error = newAction().apply(SessionTokens.generate()).failed.futureValue
      error.getMessage must be("The session doesn't exist")
    }

    "reject a revoked token" in withRepositories() { implicit repositories =>
      val user = createUser().futureValue
      val token = startSession(user.id)
      repositories.sessions.deleteAll(user.id).futureValue

      val error = newAction().apply(token).failed.futureValue
      error.getMessage must be("The session doesn't exist")
    }

    "reject the stored hash used as a token" in withRepositories() { implicit repositories =>
      val user = createUser().futureValue
      val token = startSession(user.id)

      val error = newAction().apply(SessionTokens.hash(token)).failed.futureValue
      error.getMessage must be("The session doesn't exist")
    }
  }
}
