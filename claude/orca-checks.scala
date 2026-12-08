// Shared Orca ReviewChecks for the expense-tracker flows.
// Included by both review.sc and implement.sc via `//> using file orca-checks.scala`.

import orca.{*, given}

/** Deterministic gate over the commit messages this branch adds. Reviewers only
  * ever see the code diff, so commit rules live here: a `ReviewCheck`'s findings
  * go to the fixer like a reviewer's, and the fixer (full tools) can reword the
  * offending commit.
  *
  * Checks every commit in `defaultBase..HEAD` except orca's own bookkeeping
  * commits (`orca:` subject): on a feature branch those are exactly the commits
  * that become the PR. A git failure is raised, not turned into an empty
  * message — the project rule is to fail loudly, never fabricate a default.
  *
  * It flags only what would be harmful if it reached the final commit — a Claude
  * session link, or a reference to the conversation. It deliberately does NOT
  * require a body or cap the subject length: PRs here squash-merge using the PR
  * title + description, so intermediate commit messages are discarded and the PR
  * body is the real commit body. (In the implement flow those commits are also
  * auto-generated and can't be amended, so body/length rules only produced
  * unfixable findings.)
  */
final class CommitMessageCheck extends ReviewCheck:
  def name: String = "commit-message"

  def evaluate()(using ctx: FlowContext, ev: InStage): ReviewResult =
    val base = ctx.git.defaultBase() match
      case Right(b)  => b
      case Left(_)   => "HEAD~1" // no remote base; fall back to the tip commit
    val res = os
      .proc("git", "log", "--format=%H%x1f%B%x1e", s"$base..HEAD")
      .call(cwd = ctx.workDir, check = false, stderr = os.Pipe)
    if res.exitCode != 0 then
      throw new OrcaFlowException(
        s"commit-message check could not read `git log $base..HEAD`: " +
          res.err.text().trim
      )
    val findings =
      res.out
        .text()
        .split('\u001e')
        .toList
        .map(_.trim)
        .filter(_.nonEmpty)
        .flatMap: entry =>
          entry.split('\u001f') match
            case Array(sha, message) =>
              val subject = message.linesIterator.nextOption().getOrElse("")
              if subject.startsWith("orca:") then Nil // skip orca's own commits
              else messageFindings(sha.take(8), message.trim)
            case _ => Nil
    ReviewResult(findings)

  /** Pure: the rule set over one commit message, so it can be read and tested
    * without running git. `shortSha` only names the commit in the output.
    */
  private def messageFindings(
      shortSha: String,
      message: String
  ): List[ReviewFinding] =
    val lower = message.toLowerCase(java.util.Locale.ROOT)

    def finding(
        title: String,
        description: String,
        suggestion: String
    ): ReviewFinding =
      ReviewFinding(
        title = Title(s"[$shortSha] $title"),
        description = description,
        location = None,
        suggestion = Some(suggestion),
        reopens = None
      )

    // A `Co-Authored-By: Claude` line is allowed; only a session link/footer is
    // not. The claude.ai URL check also catches a "Generated with Claude Code"
    // footer, since that comes with the session URL.
    val leaksSession =
      message.contains("claude.ai/") || message.contains("Claude-Session")

    val sessionReference = Option.when(leaksSession)(
      finding(
        "commit message links the Claude session",
        "The message references the Claude session — a claude.ai link or a " +
          "Claude-Session footer. A commit must not link the session (a " +
          "`Co-Authored-By: Claude` line is fine).",
        "Delete the claude.ai link and any Claude-Session footer, then reword " +
          "the commit."
      )
    )

    val conversationMarkers = List(
      "as requested",
      "as you asked",
      "per our conversation",
      "per your request",
      "you asked",
      "in this session",
      "the user asked",
      "as discussed"
    )

    val conversational = Option.when(conversationMarkers.exists(lower.contains))(
      finding(
        "commit message references the conversation",
        "The message refers to the chat/request (e.g. \"as requested\"). It " +
          "must stand on its own and describe the change, not how it was asked " +
          "for.",
        "Rephrase to describe the change itself; drop any reference to the " +
          "request or conversation."
      )
    )

    List(sessionReference, conversational).flatten

/** Deterministic gate over how deeply the lines this branch adds are nested.
  *
  * A line indented more than [[CodeShape.MaxDepth]] levels (2 spaces each) below
  * the member (`def`/`val`/`var`) that contains it is a method that should be
  * split: extract the inner branch into a private method, or resolve the
  * lookups first and match once on the result. Only added lines are judged, so
  * old code that is already deep never blocks an unrelated change. A git
  * failure is raised, never turned into "no findings".
  */
final class CodeShapeCheck extends ReviewCheck:
  def name: String = "code-shape"

  def evaluate()(using ctx: FlowContext, ev: InStage): ReviewResult =
    val base = ctx.git.defaultBase() match
      case Right(b) => b
      case Left(_)  => "HEAD~1"
    val res = os
      .proc("git", "diff", "-U0", "--no-color", s"$base...HEAD", "--", "*.scala")
      .call(cwd = ctx.workDir, check = false, stderr = os.Pipe)
    if res.exitCode != 0 then
      throw new OrcaFlowException(
        s"code-shape check could not read `git diff $base...HEAD`: " +
          res.err.text().trim
      )
    val findings =
      CodeShape.addedLines(res.out.text()).toList.sortBy(_._1).flatMap:
        case (file, added) =>
          val path = ctx.workDir / os.RelPath(file)
          if !os.isFile(path) then Nil
          else
            CodeShape
              .deepMembers(os.read.lines(path).toVector, added)
              .map: deep =>
                ReviewFinding(
                  title = Title(s"nested too deeply in $file"),
                  description =
                    s"Line ${deep.firstLine} is ${deep.levels} levels below " +
                      s"the member that contains it (the limit is " +
                      s"${CodeShape.MaxDepth}), ${deep.count} added line(s) " +
                      s"are over the limit in that member.",
                  location = Some(Location(file, Some(deep.firstLine))),
                  suggestion = Some(
                    "Extract the inner branch into a private method, or do " +
                      "the lookups first and match once on the result " +
                      "instead of nesting the matches."
                  ),
                  reopens = None
                )
    ReviewResult(findings)

object CodeShape:
  /** Levels of 2 spaces allowed below the enclosing member declaration. */
  val MaxDepth = 6

  /** A member that holds added lines over the limit. `firstLine` and `levels`
    * describe the first such line, 1-based.
    */
  final case class Deep(firstLine: Int, levels: Int, count: Int)

  private val container =
    """^((final|sealed|abstract|case|private|protected|open|implicit) )*(class|object|trait|enum|given)\b""".r
  private val member =
    """^((override|private|protected|final|implicit|lazy|inline|transparent|private\[\w+\]|protected\[\w+\]) )*(def|val|var)\b""".r

  /** Pure: the 1-based line numbers a `git diff -U0` adds, per file. */
  def addedLines(diff: String): Map[String, Set[Int]] =
    val hunk = """^@@ -\S+ \+(\d+)(?:,(\d+))? @@.*""".r
    var file = Option.empty[String]
    var next = 0
    val out = scala.collection.mutable.Map.empty[String, Set[Int]]
    diff.linesIterator.foreach: line =>
      if line.startsWith("+++ ") then
        file = Option.when(line.startsWith("+++ b/"))(line.drop(6))
      else
        line match
          case hunk(start, _) => next = start.toInt
          case l if l.startsWith("+") && !l.startsWith("+++") =>
            file.foreach(f => out(f) = out.getOrElse(f, Set.empty) + next)
            next += 1
          case _ => ()
    out.toMap

  /** Pure: the members of `lines` holding an added line nested over the limit.
    * Lines that are not code structure are ignored: blanks, comments, text in
    * a multiline string, and continuation lines of an open argument list.
    */
  def deepMembers(lines: Vector[String], added: Set[Int]): List[Deep] =
    val inTriple = new Array[Boolean](lines.size)
    val inParens = new Array[Boolean](lines.size)
    var tripleOpen = false
    var parens = 0
    lines.indices.foreach: i =>
      inTriple(i) = tripleOpen
      inParens(i) = parens > 0 && !tripleOpen
      val code = lines(i)
      if code.split("\"\"\"", -1).length % 2 == 0 then tripleOpen = !tripleOpen
      if !tripleOpen && !inTriple(i) then
        val bare = code
          .replaceAll("\"[^\"]*\"", "\"\"")
          .replaceAll("'.'", "' '")
          .replaceAll("//.*", "")
        parens = math.max(0, parens + bare.count(_ == '(') - bare.count(_ == ')'))

    def indent(i: Int): Int = lines(i).takeWhile(_ == ' ').length
    def skipped(i: Int): Boolean =
      val t = lines(i).trim
      t.isEmpty || inTriple(i) || t.startsWith("//") || t.startsWith("*") ||
      t.startsWith("/*")

    // The outermost member between the line and its enclosing class/object.
    def enclosing(i: Int): Option[Int] =
      var cur = indent(i)
      var found = Option.empty[Int]
      var j = i - 1
      var done = false
      while j >= 0 && !done do
        val t = lines(j).trim
        // A `)` line closes a parameter list, it is not a nesting level
        if !skipped(j) && !t.startsWith(")") && indent(j) < cur then
          cur = indent(j)
          if container.findFirstIn(t).isDefined then done = true
          else if member.findFirstIn(t).isDefined then found = Some(j)
          if cur == 0 then done = true
        j -= 1
      found

    added.toList.sorted
      .filter(n => n >= 1 && n <= lines.size)
      .map(_ - 1)
      .filter(i => !skipped(i) && !inParens(i))
      .flatMap: i =>
        enclosing(i).flatMap: m =>
          val over = indent(i) - indent(m) - 2 * MaxDepth
          Option.when(over > 0)((m, i, (indent(i) - indent(m)) / 2))
      .groupBy(_._1)
      .toList
      .sortBy(_._1)
      .map: (_, hits) =>
        val (_, i, levels) = hits.head
        Deep(firstLine = i + 1, levels = levels, count = hits.size)
