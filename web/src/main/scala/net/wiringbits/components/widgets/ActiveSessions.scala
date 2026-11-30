package net.wiringbits.components.widgets

import com.olvind.mui.muiMaterial.components as mui
import net.wiringbits.AppContext
import net.wiringbits.api.models.auth.GetSessions
import net.wiringbits.core.SafeHooks
import net.wiringbits.ui.forms.SubmitHooks
import net.wiringbits.webapp.utils.slinkyUtils.Utils.CSSPropertiesUtils
import net.wiringbits.webapp.utils.slinkyUtils.components.core.{AsyncComponent, ErrorLabel}
import net.wiringbits.webapp.utils.slinkyUtils.core.GenericHooks
import org.scalajs.dom
import org.scalajs.macrotaskexecutor.MacrotaskExecutor.Implicits.global
import slinky.core.facade.{Fragment, Hooks, ReactElement}
import slinky.core.{FunctionalComponent, KeyAddingStage, SyntheticEvent}
import slinky.web.html.{form, onSubmit}

import java.time.{Instant, ZoneId}
import java.util.UUID
import scala.util.{Failure, Success}

object ActiveSessions {
  def apply(ctx: AppContext): KeyAddingStage =
    component(Props(ctx = ctx))

  case class Props(ctx: AppContext)

  val component: FunctionalComponent[Props] = FunctionalComponent[Props] { props =>
    val (timesRefreshing, forceRefresh) = GenericHooks.useForceRefresh
    val (revokingId, setRevokingId) = Hooks.useState[Option[UUID]](None)
    val revokeSubmit = SubmitHooks.useSubmit()
    val (othersDialogOpen, setOthersDialogOpen) = Hooks.useState(false)
    val othersSubmit = SubmitHooks.useSubmit()

    val mounted = Hooks.useRef(true)
    SafeHooks.useEffect()(() => () => { mounted.current = false })

    def handleRevoke(sessionId: UUID): Unit = {
      if (!revokeSubmit.isSubmitting) {
        revokeSubmit.begin()
        othersSubmit.clearError()
        setRevokingId(Some(sessionId))
        props.ctx.api.client
          .revokeSession(sessionId)
          .onComplete {
            case Success(_) =>
              if (mounted.current) {
                revokeSubmit.reset()
                setRevokingId(None)
                forceRefresh()
              }
            case Failure(ex) =>
              if (mounted.current) {
                revokeSubmit.fail(ex.getMessage)
                setRevokingId(None)
                // The session may already be gone (revoked elsewhere or expired), so re-sync the list
                forceRefresh()
              }
          }
      }
    }

    def handleLogoutOthers(e: SyntheticEvent[?, dom.Event]): Unit = {
      e.preventDefault()
      if (!othersSubmit.isSubmitting) {
        othersSubmit.begin()
        revokeSubmit.clearError()
        props.ctx.api.client.logoutOtherSessions
          .onComplete {
            case Success(_) =>
              if (mounted.current) {
                othersSubmit.succeed()
                setOthersDialogOpen(false)
                forceRefresh()
              }
            case Failure(ex) =>
              if (mounted.current) {
                othersSubmit.fail(ex.getMessage)
                setOthersDialogOpen(false)
              }
          }
      }
    }

    def sessionRow(session: GetSessions.Session, now: Instant): ReactElement =
      mui.Box
        .withKey(session.id.toString)
        .sx(new CSSPropertiesUtils {
          display = "flex"; justifyContent = "space-between"; alignItems = "center"; gap = "12px"
        })(
          mui.Box(
            mui
              .Typography(s"Signed in ${ActiveSessionsLogic.signedInText(session.startedAt, ZoneId.systemDefault())}")
              .variant("body2"),
            mui
              .Typography(
                s"Last active ${ActiveSessionsLogic.lastActiveText(lastSeenAt = session.lastSeenAt, now = now)}"
              )
              .variant("caption")
              .color("text.secondary")
          ),
          if (session.current)
            mui.Chip.label("This device").size("small").color("primary").variant("outlined")
          else
            mui.Button
              .normal()("Sign out")
              .variant("outlined")
              .size("small")
              .disabled(revokingId.contains(session.id))
              .onClick(_ => handleRevoke(session.id))
        )

    def renderSessions(response: GetSessions.Response): ReactElement = {
      val now = Instant.now()
      val sessions = ActiveSessionsLogic.newestFirst(response.data)
      Fragment(
        sessions.map(sessionRow(_, now)),
        revokeSubmit.error.fold[ReactElement](Fragment())(ErrorLabel(_)),
        if (sessions.size > 1)
          mui.Button
            .normal()("Sign out all other devices")
            .variant("outlined")
            .disabled(othersSubmit.isSubmitting)
            .onClick(_ => setOthersDialogOpen(true))
        else Fragment(),
        othersSubmit.error.fold[ReactElement](Fragment())(ErrorLabel(_))
      )
    }

    val logoutOthersDialog =
      mui
        .Dialog(othersDialogOpen)(
          form(onSubmit := (handleLogoutOthers(_)))(
            mui.DialogTitle("Sign out all other devices?"),
            mui.DialogContent(
              mui.DialogContentText(
                "Every other device and browser will be signed out. You stay signed in on this device."
              )
            ),
            mui.DialogActions(
              mui.Button
                .normal()("Cancel")
                .disabled(othersSubmit.isSubmitting)
                .onClick(_ => setOthersDialogOpen(false)),
              mui.Button
                .normal()("Sign out others")
                .color("error")
                .`type`("submit")
                .disabled(othersSubmit.isSubmitting)
            )
          )
        )
        .onClose((_, _) => if (!othersSubmit.isSubmitting) setOthersDialogOpen(false))

    Fragment(
      AsyncComponent[GetSessions.Response](
        fetch = () => props.ctx.api.client.sessions,
        render = renderSessions,
        progressIndicator = () => Loader(props.ctx),
        watchedObjects = List(timesRefreshing)
      ),
      mui
        .Typography(
          "For each session we only store when you signed in and when it was last active, never your IP address or " +
            "device details. Sessions are deleted when you sign out, change or reset your password, or after 7 days " +
            "of inactivity (30 days at most)."
        )
        .variant("caption")
        .color("text.secondary"),
      logoutOthersDialog
    )
  }
}
