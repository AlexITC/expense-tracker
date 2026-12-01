package net.wiringbits.forms

import net.wiringbits.ui.forms.PositiveBigDecimal
import net.wiringbits.webapp.common.validators.ValidationResult
import net.wiringbits.webapp.utils.slinkyUtils.forms.FormField

/** One category split row of an expense form: a category field of type `C` and a required positive amount. `key` is a
  * stable row identity (not edited by the user) used for unique field names and the React key, so removing a row
  * doesn't shift the others' identities.
  */
case class ExpenseSplitRow[C](
    key: Int,
    category: FormField[C],
    amount: FormField[PositiveBigDecimal]
)

object ExpenseSplitRow {
  private def categoryField[C](prefix: String, key: Int, seed: ValidationResult[C]): FormField[C] =
    new FormField(
      label = "Category",
      name = s"$prefix-split-$key-category",
      required = false,
      value = Some(seed)
    )

  private def amountField(prefix: String, key: Int, value: Option[String]): FormField[PositiveBigDecimal] =
    new FormField(
      label = "Amount",
      name = s"$prefix-split-$key-amount",
      required = true,
      value = value.map(PositiveBigDecimal.validate)
    )

  def blank[C](prefix: String, key: Int, categorySeed: ValidationResult[C]): ExpenseSplitRow[C] =
    ExpenseSplitRow(
      key = key,
      category = categoryField(prefix = prefix, key = key, seed = categorySeed),
      amount = amountField(prefix = prefix, key = key, value = None)
    )

  def seeded[C](prefix: String, key: Int, categorySeed: ValidationResult[C], amount: String): ExpenseSplitRow[C] =
    ExpenseSplitRow(
      key = key,
      category = categoryField(prefix = prefix, key = key, seed = categorySeed),
      amount = amountField(prefix = prefix, key = key, value = Some(amount))
    )

  def nextKey[C](rows: List[ExpenseSplitRow[C]]): Int = rows.map(_.key).maxOption.fold(0)(_ + 1)

  /** The rows' (category, amount) pairs, or None while any row is invalid or untouched. */
  def resolve[C](rows: List[ExpenseSplitRow[C]]): Option[List[(C, BigDecimal)]] =
    rows.foldRight(Option(List.empty[(C, BigDecimal)])) { (row, acc) =>
      for {
        rest <- acc
        c <- row.category.valueOpt
        a <- row.amount.valueOpt
      } yield (c, a.value) :: rest
    }

  def remove[C](rows: List[ExpenseSplitRow[C]], key: Int): List[ExpenseSplitRow[C]] = rows.filterNot(_.key == key)

  def update[C](
      rows: List[ExpenseSplitRow[C]],
      key: Int,
      f: ExpenseSplitRow[C] => ExpenseSplitRow[C]
  ): List[ExpenseSplitRow[C]] =
    rows.map(r => if (r.key == key) f(r) else r)
}
