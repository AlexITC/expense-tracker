package net.wiringbits.components

import monix.execution.Scheduler
import monix.reactive.subjects.Var
import net.wiringbits.api.ApiClient
import net.wiringbits.api.models.auth.ExtendSession
import net.wiringbits.common.models.{Email, Name}
import net.wiringbits.core.{I18nLang, ReactTestDom}
import net.wiringbits.models.{AuthState, User}
import net.wiringbits.{API, AppContext}
import org.scalatest.matchers.must.Matchers.*
import org.scalatest.wordspec.AnyWordSpec
import slinky.core.facade.ReactElement
import sttp.client3.testing.SttpBackendStub

import scala.concurrent.{ExecutionContext, Future}

/** RULE-TE-010 justification: the component's whole contract is its mount effect (extend immediately, log out only on
  * an expired session), which a pure-function spec cannot observe.
  */
class SessionKeepAliveSpec extends AnyWordSpec with ReactTestDom {

  private class StubClient(result: => Future[ExtendSession.Response])
      extends ApiClient(ApiClient.Config("http://localhost"))(using
        ExecutionContext.parasitic,
        SttpBackendStub.asynchronousFuture
      ) {
    var extendCalls: Int = 0

    override def extendSession: Future[ExtendSession.Response] = {
      extendCalls += 1
      result
    }
  }

  // The storage service is never used by SessionKeepAlive, so null is safe here.
  private def testCtx(client: ApiClient): AppContext = {
    given Scheduler = Scheduler.trampoline()
    AppContext(
      api = API(client, null, "http://localhost"),
      $auth = Var[AuthState](
        AuthState.Authenticated(User(name = Name.trusted("Test"), email = Email.trusted("test@test.com")))
      ),
      $lang = Var[I18nLang](I18nLang.English),
      $darkMode = Var[Boolean](false),
      contactEmail = Email.trusted("test@test.com"),
      contactPhone = "+1 555 555 5555",
      // Run onComplete callbacks synchronously so the assertions observe them right after render.
      executionContext = ExecutionContext.parasitic
    )
  }

  private def mountWith(result: => Future[ExtendSession.Response]): (StubClient, AppContext) = {
    val client = new StubClient(result)
    val ctx = testCtx(client)
    render(SessionKeepAlive(ctx): ReactElement)
    (client, ctx)
  }

  "the component" should {
    "extend the session once on mount" in {
      val (client, _) = mountWith(Future.never)
      client.extendCalls mustBe 1
    }

    "log out when the server reports the session as invalid" in {
      val (_, ctx) = mountWith(Future.failed(new RuntimeException("Unauthorized: Invalid or missing authentication")))
      ctx.$auth() mustBe AuthState.Unauthenticated
    }

    "stay signed in on a transient failure" in {
      val (_, ctx) = mountWith(Future.failed(new RuntimeException("Failed to fetch")))
      ctx.$auth() mustBe a[AuthState.Authenticated]
    }
  }

  "isSessionExpired" should {
    "detect the server's invalid session message" in {
      SessionKeepAlive.isSessionExpired("Unauthorized: Invalid or missing authentication") mustBe true
    }

    "ignore unrelated errors" in {
      SessionKeepAlive.isSessionExpired("Failed to fetch") mustBe false
      SessionKeepAlive.isSessionExpired("Invalid name") mustBe false
    }

    "ignore a message that only contains the prefix later on" in {
      SessionKeepAlive.isSessionExpired("Request Unauthorized") mustBe false
    }

    "ignore an empty message" in {
      SessionKeepAlive.isSessionExpired("") mustBe false
    }
  }

  "ExtendIntervalMillis" should {
    "be 30 minutes" in {
      SessionKeepAlive.ExtendIntervalMillis mustBe 1800000.0
    }
  }
}
