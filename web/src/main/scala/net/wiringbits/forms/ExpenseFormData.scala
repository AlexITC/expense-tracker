package net.wiringbits.forms

import net.wiringbits.api.models.categories.GetCategories
import net.wiringbits.api.models.expenses.GetExpenses
import net.wiringbits.common.models.{CategoryName, MerchantName}
import net.wiringbits.ui.forms.{
  ExistingOrNewValue,
  ExistingSelections,
  ExpLocalDate,
  ExpLocalTime,
  ExpNotes,
  PositiveBigDecimal
}
import net.wiringbits.webapp.common.validators.ValidationResult
import net.wiringbits.webapp.utils.slinkyUtils.forms.{FormData, FormField}

import java.time.{LocalDate, LocalTime}
import java.util.UUID

/** The create/edit form of the expenses page: a required positive amount and date, an optional time, a pick-or-create
  * merchant and notes, plus the category split rows. Every input is a validated field. The splits' cross-field rule
  * (they must cover the amount) is checked by the page at submit, not here.
  *
  * `prefix` keeps field names (and thus DOM ids) unique, since the create and edit forms can be on screen together.
  */
case class ExpenseFormData(
    prefix: String,
    amount: FormField[PositiveBigDecimal],
    date: FormField[ExpLocalDate],
    time: FormField[Option[ExpLocalTime]],
    merchant: FormField[Option[ExistingOrNewValue[MerchantName, UUID]]],
    notes: FormField[Option[ExpNotes]],
    splits: List[ExpenseSplitRow[ExpenseFormData.SplitCategory]]
) extends FormData[ExpenseFormData.Resolved] {
  override def fields: List[FormField[?]] =
    List(amount, date, time, merchant, notes) ++ splits.flatMap(r => List(r.category, r.amount))

  override def submitRequest: Option[ExpenseFormData.Resolved] =
    for {
      a <- amount.valueOpt
      d <- date.valueOpt
      t <- time.valueOpt
      m <- merchant.valueOpt
      n <- notes.valueOpt
      s <- ExpenseSplitRow.resolve(splits)
    } yield ExpenseFormData.Resolved(
      amount = a.value,
      date = d.value,
      time = t.map(_.value),
      merchant = m,
      notes = n.map(_.string),
      splits = s
    )

  def addSplit: ExpenseFormData =
    copy(splits =
      splits :+ ExpenseSplitRow.blank(
        prefix = prefix,
        key = ExpenseSplitRow.nextKey(splits),
        categorySeed = ExpenseFormData.blankCategory
      )
    )

  def removeSplit(key: Int): ExpenseFormData = copy(splits = ExpenseSplitRow.remove(splits, key))

  def updateSplit(
      key: Int,
      f: ExpenseSplitRow[ExpenseFormData.SplitCategory] => ExpenseSplitRow[ExpenseFormData.SplitCategory]
  ): ExpenseFormData =
    copy(splits = ExpenseSplitRow.update(splits, key, f))
}

object ExpenseFormData {

  /** A split row's category: none, a picked existing one, or a typed new name created at submit. */
  type SplitCategory = Option[ExistingOrNewValue[CategoryName, UUID]]

  case class Resolved(
      amount: BigDecimal,
      date: LocalDate,
      time: Option[LocalTime],
      merchant: Option[ExistingOrNewValue[MerchantName, UUID]],
      notes: Option[String],
      splits: List[(SplitCategory, BigDecimal)]
  )

  private val blankMerchant: ValidationResult[Option[ExistingOrNewValue[MerchantName, UUID]]] =
    ValidationResult.Valid("", None)

  private val blankCategory: ValidationResult[SplitCategory] = ValidationResult.Valid("", None)

  private def build(
      prefix: String,
      amount: Option[String],
      date: Option[String],
      time: String,
      merchant: ValidationResult[Option[ExistingOrNewValue[MerchantName, UUID]]],
      notes: String,
      splits: List[(ValidationResult[SplitCategory], String)]
  ): ExpenseFormData =
    ExpenseFormData(
      prefix = prefix,
      amount = new FormField(
        label = "Amount",
        name = s"$prefix-amount",
        required = true,
        value = amount.map(PositiveBigDecimal.validate)
      ),
      date = new FormField(
        label = "Date (YYYY-MM-DD)",
        name = s"$prefix-date",
        required = true,
        value = date.map(ExpLocalDate.validate)
      ),
      time = new FormField(
        label = "Time (HH:MM, optional)",
        name = s"$prefix-time",
        required = false,
        value = Some(ExpLocalTime.optionalValidator(time))
      ),
      merchant = new FormField(
        label = "Merchant (optional)",
        name = s"$prefix-merchant",
        required = false,
        value = Some(merchant)
      ),
      notes = new FormField(
        label = "Notes (optional)",
        name = s"$prefix-notes",
        required = false,
        value = Some(ExpNotes.optionalValidator(notes))
      ),
      splits = splits.zipWithIndex.map { case ((category, amt), i) =>
        ExpenseSplitRow.seeded(prefix = prefix, key = i, categorySeed = category, amount = amt)
      }
    )

  val initial: ExpenseFormData =
    build(
      prefix = "expense-create",
      amount = None,
      date = None,
      time = "",
      merchant = blankMerchant,
      notes = "",
      splits = Nil
    )

  // A merchant id without a name, or a split category id missing from the list, seeds an invalid field, so the save is
  // blocked instead of dropping the merchant or category.
  def fromExpense(e: GetExpenses.Response.Expense, categories: List[GetCategories.Response.Category]): ExpenseFormData =
    build(
      prefix = "expense-edit",
      amount = Some(e.amount.toString),
      date = Some(e.date.toString),
      time = e.time.fold("")(_.toString),
      merchant = e.merchantId.fold(blankMerchant)(id =>
        SubscriptionFormData.asOptional(ExistingSelections.existingMerchant(e.merchantName.getOrElse(""), id))
      ),
      notes = e.notes.getOrElse(""),
      splits = e.splits.map { s =>
        val name = categories.find(_.id == s.categoryId).fold("")(_.name)
        (SubscriptionFormData.asOptional(ExistingSelections.existingCategory(name, s.categoryId)), s.amount.toString)
      }
    )
}
