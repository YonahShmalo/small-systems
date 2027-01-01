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
