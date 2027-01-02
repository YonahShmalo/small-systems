import java.nio.file.{Files, Path}
import java.security.MessageDigest

enum Verdict:
  case Below, Above, Open

// The test set is part of the experiment: if one byte changes, refuse to run.
val Frozen = "f89586db6ccd4e338b8c5f00c1b879740b4737c892769c5af9c2fb68f158d3ac"
def sha(b: Array[Byte]) = MessageDigest.getInstance("SHA-256").digest(b).map("%02x".format(_)).mkString
def load(p: Path, want: String): Vector[(String, String)] =
  val b = Files.readAllBytes(p)
  require(sha(b) == want, s"test set changed: ${sha(b)}")
  String(b).linesIterator.map(_.split('\t')).map(a => (a(0), a(1))).toVector

def kl(p: Double, q: Double) =
  def f(a: Double, b: Double) = if a == 0 then 0.0 else a * math.log(a / b)
  f(p, q) + f(1 - p, 1 - q)

// After n calls with k errors: is the error rate below or above tau?
// Chernoff: P(rate this far from tau | truth on the other side) <= exp(-n kl). Spending
// alpha / n(n+1) at step n sums to alpha, so we may look after every call and still be wrong <= alpha.
def decide(n: Int, k: Int, tau: Double, alpha: Double): Verdict =
  val p = k.toDouble / n
  if n * kl(p, tau) < math.log(n * (n + 1.0) / alpha) then Verdict.Open
  else if p < tau then Verdict.Below else Verdict.Above

// ok is lazy: each element is one model call, made only if the verdict is still open
def run(ok: LazyList[Boolean], tau: Double, alpha: Double): (Verdict, Int, Int) =
  val s = ok.scanLeft((0, 0)) { case ((n, k), b) => (n + 1, if b then k else k + 1) }.tail
            .map((n, k) => (decide(n, k, tau, alpha), n, k))
  s.find(_._1 != Verdict.Open).getOrElse(s.last)

// Iteration 2: which of two models is better? Ask both the same question. A pair where they agree
// says nothing. Among pairs where exactly one is right, "it was A" is a fair coin if the models are
// equally good, so the same `run` with tau = 1/2, fed only the disagreements, settles it.
// Below: B is wrong less often. Above: A is. Returns the verdict and the questions it took.
def duel(a: LazyList[Boolean], b: LazyList[Boolean], alpha: Double): (Verdict, Int) =
  val d = a.zip(b).zipWithIndex.collect { case ((x, y), i) if x != y => (y, i + 1) }
  if d.isEmpty then (Verdict.Open, a.size)
  else
    val (v, n, _) = run(d.map(_._1), 0.5, alpha)
    (v, if v == Verdict.Open then a.size else d(n - 1)._2)

// an unreliable gate: adds two numbers, wrong with probability p
def noisy(p: Double, r: util.Random)(q: String): String =
  val s = q.split('+').map(_.toInt).sum
  (if r.nextDouble() < p then s + 1 else s).toString

@main def gate =
  val (tau, alpha) = (0.10, 0.05)
  val tests = load(Path.of("tests.tsv"), Frozen)
  assert(util.Try(load(Path.of("gate.scala"), Frozen)).isFailure)          // any other bytes are refused

  var calls = 0
  val model = noisy(0.03, util.Random(1))
  val (v, n, k) = run(tests.to(LazyList).map { (q, a) => calls += 1; model(q) == a }, tau, alpha)
  assert(calls == n)                                                       // not one call past the verdict
  println(s"frozen set of ${tests.size}: verdict $v after $n calls ($k wrong); error < $tau with confidence ${1 - alpha}")

  val fixed = math.ceil(math.log(1 / alpha) / (2 * 0.02 * 0.02)).toInt     // Hoeffding, planned for a gap of 0.02
  val r = util.Random(2)
  for p <- List(0.01, 0.03, 0.05, 0.08, 0.12, 0.20, 0.40) do
    val runs = Vector.fill(2000)(run(LazyList.continually(r.nextDouble() >= p).take(100_000), tau, alpha))
    val wrong = runs.count(_._1 == (if p < tau then Verdict.Above else Verdict.Below))
    val open = runs.count(_._1 == Verdict.Open)
    println(f"true error $p%.2f: mean ${runs.map(_._2).sum / 2000}%5d calls (fixed plan $fixed), wrong $wrong, open $open of 2000")

  val (ma, mb) = (noisy(0.06, util.Random(3)), noisy(0.03, util.Random(4)))
  val qs = tests.to(LazyList)
  val (w, asked) = duel(qs.map((q, a) => ma(q) == a), qs.map((q, a) => mb(q) == a), alpha)
  println(s"duel on the frozen set, A wrong 6% vs B wrong 3%: verdict $w (B better) after $asked questions")
  def coin(p: Double) = LazyList.continually(r.nextDouble() >= p).take(200_000)
  for (pa, pb) <- List((0.10, 0.02), (0.06, 0.03), (0.05, 0.04), (0.05, 0.05)) do
    val runs = Vector.fill(400)(duel(coin(pa), coin(pb), alpha))
    val (b, a) = (runs.count(_._1 == Verdict.Below), runs.count(_._1 == Verdict.Above))
    println(f"A $pa%.2f vs B $pb%.2f: mean ${runs.map(_._2).sum / 400}%6d questions; B better $b, A better $a, open ${400 - a - b} of 400")
