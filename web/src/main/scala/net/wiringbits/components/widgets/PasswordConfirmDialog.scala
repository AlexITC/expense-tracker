package net.wiringbits.components.widgets

import com.olvind.mui.muiMaterial.components as mui
import net.wiringbits.common.models.Password
import net.wiringbits.webapp.common.validators.ValidationResult
import net.wiringbits.webapp.utils.slinkyUtils.components.core.ErrorLabel
import org.scalajs.dom
import slinky.core.facade.{Fragment, Hooks}
import slinky.core.{FunctionalComponent, KeyAddingStage, SyntheticEvent}
import slinky.web.html.{form, onSubmit}

/** Asks for the current password before a sensitive action, Enter submits. */
object PasswordConfirmDialog {
  def apply(
      open: Boolean,
      title: String,
      description: String,
      submitting: Boolean,
      error: Option[String],
      onConfirm: Password => Unit,
      onCancel: () => Unit
  ): KeyAddingStage =
    component(
      Props(
        open = open,
        title = title,
        description = description,
        submitting = submitting,
        error = error,
        onConfirm = onConfirm,
        onCancel = onCancel
      )
    )

  case class Props(
      open: Boolean,
      title: String,
      description: String,
      submitting: Boolean,
      error: Option[String],
      onConfirm: Password => Unit,
      onCancel: () => Unit
  )

  val component: FunctionalComponent[Props] = FunctionalComponent[Props] { props =>
    val (input, setInput) = Hooks.useState("")

    def handleSubmit(e: SyntheticEvent[?, dom.Event]): Unit = {
      e.preventDefault()
      if (!props.submitting) {
        Password.validate(input) match {
          case ValidationResult.Valid(_, password) =>
            setInput("")
            props.onConfirm(password)
          case ValidationResult.Invalid(_, _) => ()
        }
      }
    }

    mui
      .Dialog(props.open)(
        form(onSubmit := (handleSubmit(_)))(
          mui.DialogTitle(props.title),
          mui.DialogContent(
            mui.DialogContentText(props.description),
            mui.TextField
              .outlined()
              .autoFocus(true)
              .label("Current password")
              .`type`("password")
              .value(input)
              .fullWidth(true)
              .margin("normal")
              .disabled(props.submitting)
              .onChange(e => setInput(e.target.asInstanceOf[dom.HTMLInputElement].value)),
            props.error match {
              case Some(error) => ErrorLabel(error)
              case None => Fragment()
            }
          ),
          mui.DialogActions(
            mui.Button
              .normal()("Cancel")
              .disabled(props.submitting)
              .onClick { _ =>
                setInput("")
                props.onCancel()
              },
            mui.Button
              .normal()("Confirm")
              .`type`("submit")
              .disabled(props.submitting || Password.validate(input).isInstanceOf[ValidationResult.Invalid[?]])
          )
        )
      )
      .onClose((_, _) => if (!props.submitting) props.onCancel())
  }
}
