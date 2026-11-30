package net.wiringbits.actions.auth

import net.wiringbits.core.{RepositoryComponents, RepositorySpec}
import org.scalatest.concurrent.ScalaFutures.*
import org.scalatest.matchers.must.Matchers.*
import utils.{RandomData, RepositoryUtils}

import java.util.UUID

class LogoutEverywhereActionSpec extends RepositorySpec with RepositoryUtils {

  private def newAction()(using repositories: RepositoryComponents): LogoutEverywhereAction =
    new LogoutEverywhereAction(repositories.users, repositories.sessions)(using executionContext)

  private def createSession(userId: UUID)(using repositories: RepositoryComponents) =
    repositories.sessions
      .create(UUID.randomUUID(), userId = userId, tokenHash = RandomData.randomTokenHash())
      .futureValue

  "apply" should {
    "revoke every session of the user" in withRepositories() { implicit repositories =>
      val user = createUser().futureValue
      createSession(user.id)
      createSession(user.id)

      newAction().apply(user.id).futureValue

      repositories.sessions.list(user.id).futureValue must be(empty)
    }

    "not affect other users" in withRepositories() { implicit repositories =>
      val user = createUser().futureValue
      val other = createUser().futureValue
      createSession(user.id)
      val otherSession = createSession(other.id)

      newAction().apply(user.id).futureValue

      repositories.sessions.list(other.id).futureValue.map(_.id) must be(List(otherSession.id))
    }
  }
}
