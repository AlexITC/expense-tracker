package net.wiringbits.components.pages.bankstatementreview

import net.wiringbits.api.ApiClient
import net.wiringbits.api.models.bankstatements.{
  CreateExpenseFromRow,
  CreateRefundFromRow,
  GetBankStatement,
  IgnoreRow,
  LinkRowToExpense
}
import net.wiringbits.api.models.expenses.GetExpenses
import net.wiringbits.api.utils.RowRuleVerdict
import net.wiringbits.components.pages.bankstatementreview.BankStatementReviewLogic.*
import net.wiringbits.utils.ReconciliationMatcher
import org.scalatest.matchers.must.Matchers.*
import org.scalatest.wordspec.AnyWordSpec
import slinky.core.facade.SetStateHookCallback
import sttp.client3.testing.SttpBackendStub

import java.time.{Instant, LocalDate}
import java.util.UUID
import scala.collection.mutable.ListBuffer
import scala.concurrent.{ExecutionContext, Future}
import scala.scalajs.js

class BankStatementBulkRunsSpec extends AnyWordSpec {
  // Stubbed futures are already completed, so the parasitic context runs the whole loop synchronously.
  private implicit val ec: ExecutionContext = ExecutionContext.parasitic

  private val stmtId = UUID.randomUUID()

  private def sampleRow(description: String): GetBankStatement.StatementRowData =
    GetBankStatement.StatementRowData(
      id = UUID.randomUUID(),
      index = 0,
      date = LocalDate.of(2024, 3, 7),
      amount = BigDecimal("-120.00"),
      description = description,
      manuallyEdited = false,
      confirmedAt = None,
      expenseId = None,
      refundId = None,
      ignoredAt = None,
      txnType = "purchase",
      expenseMerchantId = None,
      expenseCategoryId = None
    )

  private def info(
      verdict: RowRuleVerdict.Verdict,
      resolved: Option[ResolvedImport] = None,
      refund: Option[RefundPrefill] = None
  ): RowInfo =
    RowInfo(
      verdict = verdict,
      resolved = resolved,
      refund = refund,
      prefillMerchantId = None,
      isReady = true,
      merchantName = None,
      categoryName = None,
      linkedMerchantName = None,
      linkedCategory = LinkedCategory.Unknown
    )

  /** Records every state a setter or updater produces, applying updater functions to the current value like React does.
    */
  private final class Recorder[T](initial: T) {
    var value: T = initial
    val states: ListBuffer[T] = ListBuffer.empty
    val callback: SetStateHookCallback[T] = new SetStateHookCallback[T]((arg: js.Any) => {
      value =
        if (js.typeOf(arg) == "function") arg.asInstanceOf[js.Function1[T, T]](value)
        else arg.asInstanceOf[T]
      states += value
    })
    val update: (T => T) => Unit = f => {
      value = f(value)
      states += value
    }
  }

  /** Answers the bulk calls from the given outcomes and records the calls in order. */
  private final class StubClient(
      failIgnoreFor: Set[UUID] = Set.empty,
      failRefundFor: Set[UUID] = Set.empty,
      createdExpenseId: UUID = UUID.randomUUID(),
      createdRefundId: UUID = UUID.randomUUID()
  ) extends ApiClient(ApiClient.Config("http://localhost"))(using
        ExecutionContext.parasitic,
        SttpBackendStub.asynchronousFuture
      ) {
    val calls: ListBuffer[String] = ListBuffer.empty
    val expenseNotes: ListBuffer[Option[String]] = ListBuffer.empty

    override def ignoreRow(bankStatementId: UUID, rowId: UUID): Future[IgnoreRow.Response] = {
      calls += s"ignore:$rowId"
      if (failIgnoreFor.contains(rowId)) Future.failed(new RuntimeException("boom"))
      else Future.successful(IgnoreRow.Response())
    }

    override def linkRowToExpense(
        bankStatementId: UUID,
        rowId: UUID,
        request: LinkRowToExpense.Request
    ): Future[LinkRowToExpense.Response] = {
      calls += s"link:$rowId:${request.expenseId}"
      Future.successful(LinkRowToExpense.Response())
    }

    override def createExpenseFromRow(
        bankStatementId: UUID,
        rowId: UUID,
        request: CreateExpenseFromRow.Request
    ): Future[CreateExpenseFromRow.Response] = {
      calls += s"create:$rowId:${request.receiptId}"
      expenseNotes += request.notes
      Future.successful(CreateExpenseFromRow.Response(createdExpenseId))
    }

    override def createRefundFromRow(
        bankStatementId: UUID,
        rowId: UUID,
        request: CreateRefundFromRow.Request
    ): Future[CreateRefundFromRow.Response] = {
      calls += s"refund:$rowId:${request.amount}:${request.merchantId}:${request.categoryId}:${request.notes}"
      if (failRefundFor.contains(rowId)) Future.failed(new RuntimeException("refund boom"))
      else Future.successful(CreateRefundFromRow.Response(createdRefundId))
    }
  }

  "handleBulkIgnore" should {
    "ignore rows in order, record each outcome and keep going after a failure" in {
      val ok = sampleRow("OK")
      val bad = sampleRow("BAD")
      val client = new StubClient(failIgnoreFor = Set(bad.id))
      val rows = new Recorder(List(ok, bad))
      val run = new Recorder[BulkRun](BulkRun.Idle)
      val selected = new Recorder[Set[UUID]](Set(ok.id, bad.id))

      BankStatementBulkRuns.handleBulkIgnore(
        client = client,
        stmtId = stmtId,
        ids = List(ok.id, bad.id),
        updateRows = rows.update,
        setBulkIgnore = run.callback,
        setSelectedRowIds = selected.callback
      )

      client.calls.toList mustBe List(s"ignore:${ok.id}", s"ignore:${bad.id}")
      val okResult = ok.id -> Right(())
      val badResult = bad.id -> Left("boom")
      run.states.toList mustBe List(
        BulkRun.Running(2, Nil),
        BulkRun.Running(2, List(okResult)),
        BulkRun.Running(2, List(okResult, badResult)),
        BulkRun.Done(List(okResult, badResult))
      )
      rows.value.find(_.id == ok.id).flatMap(_.ignoredAt) must not be empty
      rows.value.find(_.id == bad.id).flatMap(_.ignoredAt) mustBe None
      selected.value mustBe Set.empty
    }
  }

  "handleBulkImport" should {
    def expense(categoryId: UUID, merchantId: UUID): GetExpenses.Response.Expense =
      GetExpenses.Response.Expense(
        id = UUID.randomUUID(),
        amount = BigDecimal("120.00"),
        date = LocalDate.of(2024, 3, 7),
        time = None,
        merchantId = Some(merchantId),
        merchantName = None,
        notes = None,
        splits = List(GetExpenses.Response.Split(UUID.randomUUID(), categoryId, BigDecimal("120.00"))),
        createdAt = Instant.now(),
        bankSource = None
      )

    "link a matched expense only once per run" in {
      val categoryId = UUID.randomUUID()
      val merchantId = UUID.randomUUID()
      val exp = expense(categoryId, merchantId)
      val first = sampleRow("FIRST")
      val second = sampleRow("SECOND")
      val client = new StubClient()
      val rows = new Recorder(List(first, second))
      val run = new Recorder[BulkRun](BulkRun.Idle)

      BankStatementBulkRuns.handleBulkImport(
        client = client,
        stmtId = stmtId,
        ids = List(first.id, second.id),
        statementRows = List(first, second),
        rowInfoById = Map(first.id -> info(RowRuleVerdict.NoRule), second.id -> info(RowRuleVerdict.NoRule)),
        expenseMatchById = Map(
          first.id -> ReconciliationMatcher.AutoLink(exp.id),
          second.id -> ReconciliationMatcher.AutoLink(exp.id)
        ),
        receiptMatchById = Map.empty,
        expenseList = List(exp),
        updateRows = rows.update,
        setBulkImport = run.callback,
        setSelectedRowIds = new Recorder[Set[UUID]](Set.empty).callback,
        showToast = _ => (),
        onReceiptLinked = _ => (),
        onFinished = () => ()
      )

      client.calls.toList mustBe List(s"link:${first.id}:${exp.id}")
      val results = run.value.results
      results.map(_._1) mustBe List(first.id, second.id)
      results.head._2 mustBe Right(())
      results(1)._2.isLeft mustBe true
      run.states.toList mustBe List(
        BulkRun.Running(2, Nil),
        BulkRun.Running(2, List(results.head)),
        BulkRun.Running(2, results),
        BulkRun.Done(results)
      )
      val linked = rows.value.find(_.id == first.id).get
      linked.expenseId mustBe Some(exp.id)
      linked.expenseMerchantId mustBe Some(merchantId)
      linked.expenseCategoryId mustBe Some(categoryId)
      rows.value.find(_.id == second.id).get.expenseId mustBe None
    }

    "create, ignore, then finish the run, clear the selection, toast the summary and call the finish callback once" in {
      val categoryId = UUID.randomUUID()
      val merchantId = UUID.randomUUID()
      val createdExpenseId = UUID.randomUUID()
      val toCreate = sampleRow("CREATE")
      val toIgnore = sampleRow("IGNORE")
      val client = new StubClient(createdExpenseId = createdExpenseId)
      val rows = new Recorder(List(toCreate, toIgnore))
      val run = new Recorder[BulkRun](BulkRun.Idle)
      val selected = new Recorder[Set[UUID]](Set(toCreate.id, toIgnore.id))
      val events = ListBuffer.empty[String]
      val resolved = ResolvedImport(
        merchantId = Some(merchantId),
        categoryId = categoryId,
        categoryFromAi = false,
        notes = Some("CREATE")
      )

      BankStatementBulkRuns.handleBulkImport(
        client = client,
        stmtId = stmtId,
        ids = List(toCreate.id, toIgnore.id),
        statementRows = List(toCreate, toIgnore),
        rowInfoById = Map(
          toCreate.id -> info(RowRuleVerdict.NoRule, Some(resolved)),
          toIgnore.id -> info(RowRuleVerdict.Ignore)
        ),
        expenseMatchById = Map.empty,
        receiptMatchById = Map.empty,
        expenseList = Nil,
        updateRows = rows.update,
        setBulkImport = run.callback,
        setSelectedRowIds = selected.callback,
        showToast = msg => events += s"toast:$msg:${run.value}:${selected.value}",
        onReceiptLinked = _ => (),
        onFinished = () => events += "finished"
      )

      client.calls.toList mustBe List(s"create:${toCreate.id}:None", s"ignore:${toIgnore.id}")
      val created = rows.value.find(_.id == toCreate.id).get
      created.expenseId mustBe Some(createdExpenseId)
      created.expenseMerchantId mustBe Some(merchantId)
      created.expenseCategoryId mustBe Some(categoryId)
      rows.value.find(_.id == toIgnore.id).flatMap(_.ignoredAt) must not be empty
      val done = BulkRun.Done(List(toCreate.id -> Right(()), toIgnore.id -> Right(())))
      events.toList mustBe List(s"toast:${bulkImportSummary(0, 1, 1, 0)}:$done:Set()", "finished")
    }

    "create a refund for a rule-matched credit and count it as created" in {
      val merchantId = UUID.randomUUID()
      val categoryId = UUID.randomUUID()
      val createdRefundId = UUID.randomUUID()
      val credit = sampleRow("REFUND").copy(amount = BigDecimal("30.00"))
      val client = new StubClient(createdRefundId = createdRefundId)
      val rows = new Recorder(List(credit))
      val run = new Recorder[BulkRun](BulkRun.Idle)
      val selected = new Recorder[Set[UUID]](Set(credit.id))
      val toasts = ListBuffer.empty[String]

      BankStatementBulkRuns.handleBulkImport(
        client = client,
        stmtId = stmtId,
        ids = List(credit.id),
        statementRows = List(credit),
        rowInfoById = Map(
          credit.id -> info(
            RowRuleVerdict.SetMerchant(merchantId, categoryId = None, description = None),
            refund = Some(RefundPrefill(Some(merchantId), Some(categoryId), notes = Some("REFUND")))
          )
        ),
        expenseMatchById = Map.empty,
        receiptMatchById = Map.empty,
        expenseList = Nil,
        updateRows = rows.update,
        setBulkImport = run.callback,
        setSelectedRowIds = selected.callback,
        showToast = msg => toasts += msg,
        onReceiptLinked = _ => (),
        onFinished = () => ()
      )

      client.calls.toList mustBe List(s"refund:${credit.id}:30.00:Some($merchantId):Some($categoryId):Some(REFUND)")
      rows.value.find(_.id == credit.id).flatMap(_.refundId) mustBe Some(createdRefundId)
      toasts.toList mustBe List(bulkImportSummary(0, 1, 0, 0))
    }

    "record a failed refund, leave its row unlinked and keep going" in {
      val bad = sampleRow("BAD").copy(amount = BigDecimal("30.00"))
      val ok = sampleRow("OK").copy(amount = BigDecimal("20.00"))
      val createdRefundId = UUID.randomUUID()
      val client = new StubClient(failRefundFor = Set(bad.id), createdRefundId = createdRefundId)
      val rows = new Recorder(List(bad, ok))
      val run = new Recorder[BulkRun](BulkRun.Idle)
      val selected = new Recorder[Set[UUID]](Set(bad.id, ok.id))
      val toasts = ListBuffer.empty[String]
      val prefill = Some(RefundPrefill(None, Some(UUID.randomUUID()), notes = None))

      BankStatementBulkRuns.handleBulkImport(
        client = client,
        stmtId = stmtId,
        ids = List(bad.id, ok.id),
        statementRows = List(bad, ok),
        rowInfoById = Map(
          bad.id -> info(RowRuleVerdict.NoRule, refund = prefill),
          ok.id -> info(RowRuleVerdict.NoRule, refund = prefill)
        ),
        expenseMatchById = Map.empty,
        receiptMatchById = Map.empty,
        expenseList = Nil,
        updateRows = rows.update,
        setBulkImport = run.callback,
        setSelectedRowIds = selected.callback,
        showToast = msg => toasts += msg,
        onReceiptLinked = _ => (),
        onFinished = () => ()
      )

      rows.value.find(_.id == bad.id).flatMap(_.refundId) mustBe None
      rows.value.find(_.id == ok.id).flatMap(_.refundId) mustBe Some(createdRefundId)
      run.value mustBe BulkRun.Done(List(bad.id -> Left("refund boom"), ok.id -> Right(())))
      toasts.toList mustBe List(bulkImportSummary(0, 1, 0, 1))
    }
    "attach a matched receipt to a created expense and report it, but only link an AutoLink row" in {
      val categoryId = UUID.randomUUID()
      val exp = expense(categoryId, UUID.randomUUID())
      val toCreate = sampleRow("CREATE")
      val toLink = sampleRow("LINK")
      val createReceipt = UUID.randomUUID()
      val linkReceipt = UUID.randomUUID()
      val client = new StubClient()
      val linkedReceipts = ListBuffer.empty[UUID]
      val resolved = ResolvedImport(merchantId = None, categoryId = categoryId, categoryFromAi = false, notes = None)

      BankStatementBulkRuns.handleBulkImport(
        client = client,
        stmtId = stmtId,
        ids = List(toCreate.id, toLink.id),
        statementRows = List(toCreate, toLink),
        rowInfoById = Map(
          toCreate.id -> info(RowRuleVerdict.NoRule, Some(resolved)),
          toLink.id -> info(RowRuleVerdict.NoRule, Some(resolved))
        ),
        expenseMatchById = Map(toLink.id -> ReconciliationMatcher.AutoLink(exp.id)),
        receiptMatchById = Map(toCreate.id -> createReceipt, toLink.id -> linkReceipt),
        expenseList = List(exp),
        updateRows = new Recorder(List(toCreate, toLink)).update,
        setBulkImport = new Recorder[BulkRun](BulkRun.Idle).callback,
        setSelectedRowIds = new Recorder[Set[UUID]](Set.empty).callback,
        showToast = _ => (),
        onReceiptLinked = id => linkedReceipts += id,
        onFinished = () => ()
      )

      client.calls.toList mustBe List(s"create:${toCreate.id}:Some($createReceipt)", s"link:${toLink.id}:${exp.id}")
      linkedReceipts.toList mustBe List(createReceipt)
    }

    "send the resolved notes, not the row description, on created expenses and refunds" in {
      val debit = sampleRow("BANK TEXT DEBIT")
      val credit = sampleRow("BANK TEXT CREDIT").copy(amount = BigDecimal("30.00"))
      val client = new StubClient()
      val resolved = ResolvedImport(
        merchantId = None,
        categoryId = UUID.randomUUID(),
        categoryFromAi = false,
        notes = Some("Rule expense notes")
      )
      val prefill = RefundPrefill(None, Some(UUID.randomUUID()), notes = Some("Rule refund notes"))

      BankStatementBulkRuns.handleBulkImport(
        client = client,
        stmtId = stmtId,
        ids = List(debit.id, credit.id),
        statementRows = List(debit, credit),
        rowInfoById = Map(
          debit.id -> info(RowRuleVerdict.NoRule, Some(resolved)),
          credit.id -> info(RowRuleVerdict.NoRule, refund = Some(prefill))
        ),
        expenseMatchById = Map.empty,
        receiptMatchById = Map.empty,
        expenseList = Nil,
        updateRows = new Recorder(List(debit, credit)).update,
        setBulkImport = new Recorder[BulkRun](BulkRun.Idle).callback,
        setSelectedRowIds = new Recorder[Set[UUID]](Set.empty).callback,
        showToast = _ => (),
        onReceiptLinked = _ => (),
        onFinished = () => ()
      )

      client.expenseNotes.toList mustBe List(Some("Rule expense notes"))
      client.calls.toList.last mustBe s"refund:${credit.id}:30.00:None:${prefill.categoryId}:Some(Rule refund notes)"
    }
  }
}
