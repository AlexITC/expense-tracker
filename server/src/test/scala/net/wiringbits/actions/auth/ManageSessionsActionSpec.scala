package net.wiringbits.actions.auth

import net.wiringbits.api.models.auth.AuthenticatedSession
import net.wiringbits.core.{RepositoryComponents, RepositorySpec}
import org.scalatest.concurrent.ScalaFutures.*
import org.scalatest.matchers.must.Matchers.*
import utils.{RandomData, RepositoryUtils}

import java.time.Clock
import java.util.UUID

class ManageSessionsActionSpec extends RepositorySpec with RepositoryUtils {

  private def newAction()(using repositories: RepositoryComponents): ManageSessionsAction =
    new ManageSessionsAction(repositories.sessions)(using executionContext)

  private def createSession(userId: UUID)(using repositories: RepositoryComponents): AuthenticatedSession = {
    val session = repositories.sessions
      .create(UUID.randomUUID(), userId = userId, tokenHash = RandomData.randomTokenHash())
      .futureValue
    AuthenticatedSession(userId = userId, sessionId = session.id)
  }

  private def sessionIds(userId: UUID)(using repositories: RepositoryComponents): Set[UUID] =
    repositories.sessions.list(userId).futureValue.map(_.id).toSet

  "logout" should {
    "revoke only the current session" in withRepositories() { implicit repositories =>
      val user = createUser().futureValue
      val current = createSession(user.id)
      val other = createSession(user.id)

      newAction().logout(current).futureValue

      sessionIds(user.id) must be(Set(other.sessionId))
    }
  }

  "logoutOthers" should {
    "keep the current session and revoke the others" in withRepositories() { implicit repositories =>
      val user = createUser().futureValue
      val current = createSession(user.id)
      createSession(user.id)
      val otherUser = createUser().futureValue
      val otherUserSession = createSession(otherUser.id)

      newAction().logoutOthers(current).futureValue

      sessionIds(user.id) must be(Set(current.sessionId))
      sessionIds(otherUser.id) must be(Set(otherUserSession.sessionId))
    }
  }

  "extend" should {
    "return a future expiry" in withRepositories() { implicit repositories =>
      val user = createUser().futureValue
      val current = createSession(user.id)

      val response = newAction().extend(current).futureValue

      response.expiresOn.isAfter(Clock.systemUTC.instant()) must be(true)
    }

    "fail for a revoked session" in withRepositories() { implicit repositories =>
      val user = createUser().futureValue
      val current = createSession(user.id)
      repositories.sessions.deleteAll(user.id).futureValue

      newAction().extend(current).failed.futureValue.getMessage must be("The session doesn't exist")
    }
  }

  "list" should {
    "return the user's sessions, marking only the current one" in withRepositories() { implicit repositories =>
      val user = createUser().futureValue
      val current = createSession(user.id)
      val other = createSession(user.id)
      val otherUser = createUser().futureValue
      createSession(otherUser.id)

      val data = newAction().list(current).futureValue.data

      data.map(_.id).toSet must be(Set(current.sessionId, other.sessionId))
      data.filter(_.current).map(_.id) must be(List(current.sessionId))
    }
  }

  "revoke" should {
    "revoke only the given session" in withRepositories() { implicit repositories =>
      val user = createUser().futureValue
      val current = createSession(user.id)
      val target = createSession(user.id)
      val untouched = createSession(user.id)

      newAction().revoke(current, target.sessionId).futureValue

      sessionIds(user.id) must be(Set(current.sessionId, untouched.sessionId))
    }

    "reject the current session" in withRepositories() { implicit repositories =>
      val user = createUser().futureValue
      val current = createSession(user.id)

      newAction()
        .revoke(current, current.sessionId)
        .failed
        .futureValue
        .getMessage must be("Use logout to end the current session")
      sessionIds(user.id) must be(Set(current.sessionId))
    }

    "reject another user's session" in withRepositories() { implicit repositories =>
      val user = createUser().futureValue
      val current = createSession(user.id)
      val otherUser = createUser().futureValue
      val foreign = createSession(otherUser.id)

      newAction().revoke(current, foreign.sessionId).failed.futureValue.getMessage must be("The session doesn't exist")
      sessionIds(otherUser.id) must be(Set(foreign.sessionId))
    }

    "reject an unknown session" in withRepositories() { implicit repositories =>
      val user = createUser().futureValue
      val current = createSession(user.id)

      newAction().revoke(current, UUID.randomUUID()).failed.futureValue.getMessage must be("The session doesn't exist")
    }
  }
}
