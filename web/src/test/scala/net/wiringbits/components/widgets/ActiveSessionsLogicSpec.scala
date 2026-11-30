package net.wiringbits.components.widgets

import net.wiringbits.api.models.auth.GetSessions
import org.scalatest.matchers.must.Matchers.*
import org.scalatest.wordspec.AnyWordSpec

import java.time.{Duration, Instant, ZoneOffset}
import java.util.UUID

class ActiveSessionsLogicSpec extends AnyWordSpec {

  private val now = Instant.parse("2026-11-30T14:05:00Z")

  private def session(startedAt: Instant): GetSessions.Session =
    GetSessions.Session(
      id = UUID.randomUUID(),
      startedAt = startedAt,
      lastSeenAt = startedAt,
      expiresOn = startedAt.plus(Duration.ofDays(7)),
      current = false
    )

  "newestFirst" should {
    "sort sessions by startedAt descending" in {
      val oldest = session(now.minus(Duration.ofDays(3)))
      val middle = session(now.minus(Duration.ofDays(1)))
      val newest = session(now)
      ActiveSessionsLogic.newestFirst(List(middle, oldest, newest)) mustBe List(newest, middle, oldest)
    }

    "return an empty list unchanged" in {
      ActiveSessionsLogic.newestFirst(Nil) mustBe Nil
    }
  }

  "signedInText" should {
    "format the instant as a local date and time in the given zone" in {
      ActiveSessionsLogic.signedInText(now, ZoneOffset.UTC) mustBe "2026-11-30 14:05"
    }

    "apply the zone offset" in {
      ActiveSessionsLogic.signedInText(now, ZoneOffset.ofHours(-6)) mustBe "2026-11-30 08:05"
    }
  }

  "lastActiveText" should {
    def ago(d: Duration): String = ActiveSessionsLogic.lastActiveText(now.minus(d), now)

    "say within the last hour for the same instant" in {
      ago(Duration.ZERO) mustBe "Within the last hour"
    }

    "say within the last hour just under one hour" in {
      ago(Duration.ofMinutes(59).plusSeconds(59)) mustBe "Within the last hour"
    }

    "say 1 hour ago at exactly one hour" in {
      ago(Duration.ofHours(1)) mustBe "1 hour ago"
    }

    "use the plural for several hours" in {
      ago(Duration.ofHours(2)) mustBe "2 hours ago"
    }

    "say 23 hours ago just under one day" in {
      ago(Duration.ofHours(24).minusSeconds(1)) mustBe "23 hours ago"
    }

    "say 1 day ago at exactly one day" in {
      ago(Duration.ofDays(1)) mustBe "1 day ago"
    }

    "say 1 day ago just under two days" in {
      ago(Duration.ofDays(2).minusSeconds(1)) mustBe "1 day ago"
    }

    "use the plural for several days" in {
      ago(Duration.ofDays(6)) mustBe "6 days ago"
    }

    "treat a future timestamp as within the last hour" in {
      ActiveSessionsLogic.lastActiveText(now.plus(Duration.ofHours(3)), now) mustBe "Within the last hour"
    }
  }
}
