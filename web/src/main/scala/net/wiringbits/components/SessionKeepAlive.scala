package net.wiringbits.components

import net.wiringbits.AppContext
import net.wiringbits.core.SafeHooks
import org.scalajs.dom
import slinky.core.facade.Fragment
import slinky.core.{FunctionalComponent, KeyAddingStage}

import scala.concurrent.ExecutionContext
import scala.util.{Failure, Success}

/** Keeps the server-side session alive while the user is signed in, and logs out locally once the server reports it as
  * expired or revoked. Mounted once per authenticated period by AppRouter.
  */
object SessionKeepAlive {
  def apply(ctx: AppContext): KeyAddingStage =
    component(Props(ctx = ctx))

  case class Props(ctx: AppContext)

  // The server only writes an extension at most once per hour, so 30 minutes keeps an active tab well within the
  // 7 day idle timeout without generating needless traffic.
  val ExtendIntervalMillis: Double = 30 * 60 * 1000

  // HTTP status codes are not exposed by ApiClient, an invalid session surfaces as this message prefix.
  def isSessionExpired(message: String): Boolean =
    message.startsWith("Unauthorized")

  val component: FunctionalComponent[Props] = FunctionalComponent[Props] { props =>
    implicit val ec: ExecutionContext = props.ctx.executionContext

    SafeHooks.useEffect()(() => {
      def extend(): Unit =
        props.ctx.api.client.extendSession.onComplete {
          case Success(_) => ()
          case Failure(ex) if isSessionExpired(ex.getMessage) => props.ctx.loggedOut()
          // Transient failures (e.g. network) are retried on the next tick.
          case Failure(_) => ()
        }

      extend()
      val timer = dom.window.setInterval(() => extend(), ExtendIntervalMillis)
      () => { dom.window.clearInterval(timer); () }
    })

    Fragment()
  }
}
