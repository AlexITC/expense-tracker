package net.wiringbits.repositories

import anorm.SqlStringInterpolation
import net.wiringbits.config.SessionsConfig
import net.wiringbits.core.{RepositoryComponents, RepositorySpec}
import org.scalatest.concurrent.ScalaFutures.*
import org.scalatest.matchers.must.Matchers.*
import utils.{Executors, RandomData, RepositoryUtils}

import java.time.{Clock, Instant, ZoneOffset}
import java.time.temporal.ChronoUnit
import java.util.UUID
import scala.concurrent.duration.DurationInt

class SessionsRepositorySpec extends RepositorySpec with RepositoryUtils {

  private val t0 = Instant.now().truncatedTo(ChronoUnit.MILLIS)
  private val config = SessionsConfig(idleTimeout = 7.days, extendEvery = 1.hour, maxAge = 30.days)

  // The database is shared with the controller specs running in parallel, and creating a session sweeps the expired
  // ones of every user. So a session must never be created at a time past what is live for the real clock, otherwise
  // it would delete the sessions of the other specs.
  private def at(instant: Instant)(using repositories: RepositoryComponents): SessionsRepository =
    new SessionsRepository(repositories.database, config)(using
      Executors.databaseEC,
      Clock.fixed(instant, ZoneOffset.UTC)
    )

  private def days(n: Long): Instant = t0.plus(n, ChronoUnit.DAYS)
  private def hours(n: Long): Instant = t0.plus(n, ChronoUnit.HOURS)

  private def createSession(userId: UUID, startedAt: Instant = t0)(using RepositoryComponents) =
    at(startedAt).create(UUID.randomUUID(), userId = userId, tokenHash = RandomData.randomTokenHash()).futureValue

  "create" should {
    "set the expiry to start + idle timeout" in withRepositories() { implicit repositories =>
      val user = createUser().futureValue
      val session = createSession(user.id)
      session.startedAt must be(t0)
      session.lastSeenAt must be(t0)
      session.expiresOn must be(days(7))
      at(t0).findValid(session.tokenHash).futureValue must be(Some(session))
    }

    "fail when the user doesn't exist" in withRepositories() { implicit repositories =>
      val ex = intercept[RuntimeException] {
        at(t0)
          .create(UUID.randomUUID(), userId = UUID.randomUUID(), tokenHash = RandomData.randomTokenHash())
          .futureValue
      }
      ex.getCause.getMessage must include("sessions_users_fk")
    }

    "fail on a duplicated token hash" in withRepositories() { implicit repositories =>
      val userA = createUser().futureValue
      val userB = createUser().futureValue
      val tokenHash = RandomData.randomTokenHash()
      at(t0).create(UUID.randomUUID(), userId = userA.id, tokenHash = tokenHash).futureValue
      val ex = intercept[RuntimeException] {
        at(t0).create(UUID.randomUUID(), userId = userB.id, tokenHash = tokenHash).futureValue
      }
      ex.getCause.getMessage must include("sessions_token_hash_unique")
    }

    "delete other users' expired sessions" in withRepositories() { implicit repositories =>
      val userA = createUser().futureValue
      val userB = createUser().futureValue
      // started over a week ago, so it is expired against the real clock too
      val expired = createSession(userA.id, startedAt = t0.minus(8, ChronoUnit.DAYS))
      val live = createSession(userA.id, startedAt = days(1))
      createSession(userB.id)

      val remaining = repositories.database.withConnection { implicit conn =>
        SQL"SELECT id::TEXT AS id FROM sessions WHERE user_id = ${userA.id.toString}::UUID"
          .as(anorm.SqlParser.str("id").*)
      }
      remaining must be(List(live.id.toString))
      remaining must not contain expired.id.toString
    }
  }

  "findValid" should {
    "find a live session" in withRepositories() { implicit repositories =>
      val user = createUser().futureValue
      val session = createSession(user.id)
      at(days(6)).findValid(session.tokenHash).futureValue must be(Some(session))
    }

    "return None for an unknown hash" in withRepositories() { implicit repositories =>
      at(t0).findValid(RandomData.randomTokenHash()).futureValue must be(None)
    }

    "return None for an idle-expired session and delete it" in withRepositories() { implicit repositories =>
      val user = createUser().futureValue
      val session = createSession(user.id)
      at(days(7)).findValid(session.tokenHash).futureValue must be(None)
      at(t0).findValid(session.tokenHash).futureValue must be(None)
    }

    "return None past the absolute max age even when expires_on was pushed beyond it" in withRepositories() {
      implicit repositories =>
        val user = createUser().futureValue
        val session = createSession(user.id)
        repositories.database.withConnection { implicit conn =>
          SQL"UPDATE sessions SET expires_on = ${days(60)} WHERE id = ${session.id.toString}::UUID".executeUpdate()
        }
        at(days(29)).findValid(session.tokenHash).futureValue.map(_.id) must be(Some(session.id))
        at(days(30)).findValid(session.tokenHash).futureValue must be(None)
        at(days(29)).findValid(session.tokenHash).futureValue must be(None)
    }
  }

  "extend" should {
    "move the expiry from now" in withRepositories() { implicit repositories =>
      val user = createUser().futureValue
      val session = createSession(user.id)
      at(days(2)).extend(sessionId = session.id, userId = user.id).futureValue must be(days(9))
      at(days(2)).findValid(session.tokenHash).futureValue.map(s => (s.expiresOn, s.lastSeenAt)) must be(
        Some((days(9), days(2)))
      )
    }

    "change nothing within the extension interval" in withRepositories() { implicit repositories =>
      val user = createUser().futureValue
      val session = createSession(user.id)
      val within = t0.plus(59, ChronoUnit.MINUTES)
      at(within).extend(sessionId = session.id, userId = user.id).futureValue must be(days(7))
      at(within).findValid(session.tokenHash).futureValue must be(Some(session))
    }

    "extend again once the interval has passed" in withRepositories() { implicit repositories =>
      val user = createUser().futureValue
      val session = createSession(user.id)
      at(hours(1)).extend(sessionId = session.id, userId = user.id).futureValue must be(
        days(7).plus(1, ChronoUnit.HOURS)
      )
      at(hours(1).plusSeconds(1)).extend(sessionId = session.id, userId = user.id).futureValue must be(
        days(7).plus(1, ChronoUnit.HOURS)
      )
      at(hours(2)).extend(sessionId = session.id, userId = user.id).futureValue must be(
        days(7).plus(2, ChronoUnit.HOURS)
      )
    }

    "never exceed started_at + max age across repeated extensions" in withRepositories() { implicit repositories =>
      val user = createUser().futureValue
      val session = createSession(user.id)
      val results = (5L to 29L by 5L).map(d => at(days(d)).extend(sessionId = session.id, userId = user.id).futureValue)
      results.foreach(r => r.isAfter(days(30)) must be(false))
      results.last must be(days(30))
      at(days(30)).findValid(session.tokenHash).futureValue must be(None)
    }

    "fail for an expired session" in withRepositories() { implicit repositories =>
      val user = createUser().futureValue
      val session = createSession(user.id)
      at(days(7)).extend(sessionId = session.id, userId = user.id).failed.futureValue.getMessage must be(
        "The session doesn't exist"
      )
    }

    "fail for another user's session" in withRepositories() { implicit repositories =>
      val userA = createUser().futureValue
      val userB = createUser().futureValue
      val session = createSession(userA.id)
      at(hours(2)).extend(sessionId = session.id, userId = userB.id).failed.futureValue.getMessage must be(
        "The session doesn't exist"
      )
      at(hours(2)).findValid(session.tokenHash).futureValue must be(Some(session))
    }
  }

  "list" should {
    "be user scoped, newest first and skip expired sessions" in withRepositories() { implicit repositories =>
      val userA = createUser().futureValue
      val userB = createUser().futureValue
      createSession(userA.id)
      val older = createSession(userA.id, startedAt = days(3))
      val newer = createSession(userA.id, startedAt = days(5))
      createSession(userB.id, startedAt = days(5))

      at(days(8)).list(userA.id).futureValue.map(_.id) must be(List(newer.id, older.id))
    }

    "skip sessions past the absolute max age even when expires_on was pushed beyond it" in withRepositories() {
      implicit repositories =>
        val user = createUser().futureValue
        val session = createSession(user.id)
        repositories.database.withConnection { implicit conn =>
          SQL"UPDATE sessions SET expires_on = ${days(60)} WHERE id = ${session.id.toString}::UUID".executeUpdate()
        }
        at(days(29)).list(user.id).futureValue.map(_.id) must be(List(session.id))
        at(days(30)).list(user.id).futureValue must be(empty)
    }
  }

  "delete" should {
    "be user scoped" in withRepositories() { implicit repositories =>
      val userA = createUser().futureValue
      val userB = createUser().futureValue
      val session = createSession(userA.id)

      at(t0).delete(sessionId = session.id, userId = userB.id).futureValue must be(0)
      at(t0).findValid(session.tokenHash).futureValue must be(Some(session))
      at(t0).delete(sessionId = session.id, userId = userA.id).futureValue must be(1)
      at(t0).findValid(session.tokenHash).futureValue must be(None)
    }
  }

  "deleteOthers" should {
    "keep the given session and other users' sessions" in withRepositories() { implicit repositories =>
      val userA = createUser().futureValue
      val userB = createUser().futureValue
      val keep = createSession(userA.id)
      createSession(userA.id)
      createSession(userA.id)
      val foreign = createSession(userB.id)

      at(t0).deleteOthers(userId = userA.id, keepSessionId = keep.id).futureValue
      at(t0).list(userA.id).futureValue.map(_.id) must be(List(keep.id))
      at(t0).list(userB.id).futureValue.map(_.id) must be(List(foreign.id))
    }
  }

  "deleteAll" should {
    "remove only the given user's sessions" in withRepositories() { implicit repositories =>
      val userA = createUser().futureValue
      val userB = createUser().futureValue
      createSession(userA.id)
      createSession(userA.id)
      val foreign = createSession(userB.id)

      at(t0).deleteAll(userA.id).futureValue
      at(t0).list(userA.id).futureValue must be(empty)
      at(t0).list(userB.id).futureValue.map(_.id) must be(List(foreign.id))
    }
  }

  "deleting the user" should {
    "cascade to their sessions" in withRepositories() { implicit repositories =>
      val user = createUser().futureValue
      val session = createSession(user.id)
      repositories.database.withConnection { implicit conn =>
        // user_tokens has no cascade, so the user's verification token goes first
        SQL"DELETE FROM user_tokens WHERE user_id = ${user.id.toString}::UUID".executeUpdate()
        SQL"DELETE FROM users WHERE user_id = ${user.id.toString}::UUID".executeUpdate()
      }
      at(t0).findValid(session.tokenHash).futureValue must be(None)
    }
  }
}
