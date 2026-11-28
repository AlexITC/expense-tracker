package net.wiringbits.repositories

import net.wiringbits.core.RepositorySpec
import org.scalatest.OptionValues.convertOptionToValuable
import org.scalatest.concurrent.ScalaFutures.*
import org.scalatest.matchers.must.Matchers.*
import utils.{Executors, RandomData, RepositoryUtils}

import java.time.{Clock, Instant, ZoneOffset}
import java.time.temporal.ChronoUnit
import java.util.UUID

class McpRepositorySpec extends RepositorySpec with RepositoryUtils {

  private val createdAt = Instant.now()

  "create" should {
    "work" in withRepositories() { implicit repositories =>
      val user = createUser().futureValue
      repositories.mcp.create(UUID.randomUUID(), user.id, RandomData.randomTokenHash(), createdAt).futureValue
    }

    "fail when the user doesn't exist" in withRepositories() { implicit repositories =>
      val ex = intercept[RuntimeException] {
        repositories.mcp
          .create(UUID.randomUUID(), UUID.randomUUID(), RandomData.randomTokenHash(), createdAt)
          .futureValue
      }
      ex.getCause.getMessage must include("mcp_api_token_users_fk")
    }

    "fail on duplicate token hash across different users" in withRepositories() { implicit repositories =>
      val userA = createUser().futureValue
      val userB = createUser().futureValue
      val tokenHash = RandomData.randomTokenHash()
      repositories.mcp.create(UUID.randomUUID(), userA.id, tokenHash, createdAt).futureValue

      val ex = intercept[RuntimeException] {
        repositories.mcp.create(UUID.randomUUID(), userB.id, tokenHash, createdAt).futureValue
      }
      ex.getCause.getMessage must include("mcp_api_token_token_hash_unique")
    }

    "revoke the user's previous token when a new one is created" in withRepositories() { implicit repositories =>
      val user = createUser().futureValue
      val oldHash = RandomData.randomTokenHash()
      val newHash = RandomData.randomTokenHash()
      repositories.mcp.create(UUID.randomUUID(), user.id, oldHash, createdAt).futureValue

      repositories.mcp.create(UUID.randomUUID(), user.id, newHash, createdAt).futureValue

      repositories.mcp.findByTokenHash(oldHash).futureValue must be(None)
      repositories.mcp.findByTokenHash(newHash).futureValue must not be None
    }
  }

  "findByTokenHash" should {
    "return the token and set last_used_at when it exists" in withRepositories() { implicit repositories =>
      val user = createUser().futureValue
      val id = UUID.randomUUID()
      val tokenHash = RandomData.randomTokenHash()
      repositories.mcp.create(id, user.id, tokenHash, createdAt).futureValue

      val result = repositories.mcp.findByTokenHash(tokenHash).futureValue.value
      result.id must be(id)
      result.userId must be(user.id)
      result.lastUsedAt must be(None)

      val secondLookup = repositories.mcp.findByTokenHash(tokenHash).futureValue.value
      secondLookup.lastUsedAt must not be None
    }

    "refresh last_used_at only once it is older than 5 minutes on the injected clock" in withRepositories() {
      implicit repositories =>
        val user = createUser().futureValue
        val tokenHash = RandomData.randomTokenHash()
        repositories.mcp.create(UUID.randomUUID(), user.id, tokenHash, createdAt).futureValue
        def lookupAt(instant: Instant) =
          new McpRepository(repositories.database)(using Executors.databaseEC, Clock.fixed(instant, ZoneOffset.UTC))
            .findByTokenHash(tokenHash)
            .futureValue
            .value
        val start = Instant.parse("2030-01-01T00:00:00Z")

        lookupAt(start)
        lookupAt(start.plus(4, ChronoUnit.MINUTES)).lastUsedAt must be(Some(start))

        lookupAt(start.plus(6, ChronoUnit.MINUTES))
        lookupAt(start.plus(7, ChronoUnit.MINUTES)).lastUsedAt must be(Some(start.plus(6, ChronoUnit.MINUTES)))
    }

    "return None when the token doesn't exist" in withRepositories() { implicit repositories =>
      repositories.mcp.findByTokenHash(RandomData.randomTokenHash()).futureValue must be(None)
    }
  }
}
