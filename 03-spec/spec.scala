type Dist = Vector[Double]
type Model = Int => Dist                       // last token => distribution of the next

final case class Rng(s: Long):                 // splitmix64; the state is a value, so every run replays
  def u: (Double, Rng) =
    val a = s + 0x9E3779B97F4A7C15L
    val b = (a ^ (a >>> 30)) * 0xBF58476D1CE4E5B9L
    val c = (b ^ (b >>> 27)) * 0x94D049BB133111EBL
    (((c ^ (c >>> 31)) >>> 11).toDouble / (1L << 53), Rng(a))

def sample(d: Dist, u: Double): Int = d.scanLeft(0.0)(_ + _).tail.indexWhere(_ > u) match
  case -1 => d.size - 1
  case i  => i

def residual(p: Dist, q: Dist): Dist =
  val d = p.zip(q).map((a, b) => (a - b) max 0.0)
  d.map(_ / d.sum)

def tv(p: Dist, q: Dist) = p.zip(q).map((a, b) => (a - b).abs).sum / 2

// the draft q guesses k tokens one after another
def draft(q: Model, x: Int, k: Int, r: Rng): (List[Int], Rng) =
  if k == 0 then (Nil, r)
  else
    val (u, r1) = r.u
    val y = sample(q(x), u)
    val (ys, r2) = draft(q, y, k - 1, r1)
    (y :: ys, r2)

// The target p checks the guesses (one batched call in a real server). Keep y with probability
// min(1, p(y)/q(y)); at the first refusal draw from what q under-covered, max(0, p - q), and stop.
// Kept or replaced, each emitted token is distributed exactly as p.
def verify(p: Model, q: Model, x: Int, ys: List[Int], r: Rng): (List[Int], Rng) = ys match
  case Nil =>
    val (u, r1) = r.u
    (List(sample(p(x), u)), r1)                // every guess kept: the same call yields one more token
  case y :: rest =>
    val (u, r1) = r.u
    if u * q(x)(y) < p(x)(y) then
      val (zs, r2) = verify(p, q, y, rest, r1)
      (y :: zs, r2)
    else
      val (v, r2) = r1.u
      (List(sample(residual(p(x), q(x)), v)), r2)

// one list of tokens per call to the target
def spec(p: Model, q: Model, k: Int, x0: Int, r0: Rng): LazyList[List[Int]] =
  LazyList.unfold((x0, r0)) { (x, r) =>
    val (ys, r1) = draft(q, x, k, r)
    val (zs, r2) = verify(p, q, x, ys, r1)
    Some((zs, (zs.last, r2)))
  }

// Iteration 2: drafts all the way down. What spec emits is distributed exactly as its target, so
// those tokens are a legitimate draft for a bigger target: tiny t drafts for middle m, and m's
// verified tokens are then checked by p with q = m. `take` gathers k such tokens from context x
// and counts its calls to m; drafting them directly would have cost k calls.
def take(m: Model, t: Model, k: Int, x: Int, r: Rng, calls: Int = 0): (List[Int], Rng, Int) =
  if k == 0 then (Nil, r, calls)
  else
    val (ys, r1) = draft(t, x, k, r)
    val (zs, r2) = verify(m, t, x, ys, r1)
    val got = zs.take(k)
    val (rest, r3, c) = take(m, t, k - got.size, got.last, r2, calls + 1)
    (got ::: rest, r3, c)

// (tokens, calls to m) per call to the target
def cascade(p: Model, m: Model, t: Model, k: Int, x0: Int, r0: Rng): LazyList[(List[Int], Int)] =
  LazyList.unfold((x0, r0)) { (x, r) =>
    val (ys, r1, calls) = take(m, t, k, x, r)
    val (zs, r2) = verify(p, m, x, ys, r1)
    Some(((zs, calls), (zs.last, r2)))
  }

def direct(p: Model, x0: Int, r0: Rng): LazyList[Int] =
  LazyList.unfold((x0, r0)) { (x, r) => val (u, r1) = r.u; val y = sample(p(x), u); Some((y, (y, r1))) }

def random(v: Int, r: Rng): (Vector[Dist], Rng) =
  val (us, r1) = (1 to v * v).foldLeft((Vector.empty[Double], r)) { case ((a, r), _) => val (u, r1) = r.u; (a :+ u * u * u, r1) }
  (us.grouped(v).map(d => d.map(_ / d.sum)).toVector, r1)

def bigrams(xs: Iterator[Int], v: Int, n: Int): Dist =
  val c = Array.fill(v * v)(0.0)
  xs.take(n).sliding(2).foreach(w => c(w(0) * v + w(1)) += 1.0 / (n - 1))
  c.toVector

@main def specMain =
  val (v, n) = (12, 1_000_000)
  val (p, r1) = random(v, Rng(1))
  val (noise, _) = random(v, r1)
  def mix(l: Double): Vector[Dist] = p.zip(noise).map((a, b) => a.zip(b).map((x, y) => (1 - l) * x + l * y))

  // exact, no sampling: P(emit y) = q(y) min(1, p(y)/q(y)) + P(refuse) residual(y) must equal p(y)
  val q = mix(0.3)
  for x <- 0 until v; y <- 0 until v do
    val out = (p(x)(y) min q(x)(y)) + tv(p(x), q(x)) * residual(p(x), q(x))(y)
    assert((out - p(x)(y)).abs < 1e-12)
  println("accept/reject identity holds for every (context, token): output distribution = target, exactly")

  val a = bigrams(spec(p, q, 4, 0, Rng(2)).flatten.iterator, v, n)
  val b = bigrams(direct(p, 0, Rng(3)).iterator, v, n)
  val c = bigrams(direct(p, 0, Rng(4)).iterator, v, n)
  println(f"$n tokens, bigram distance: speculative vs direct ${tv(a, b)}%.4f, direct vs direct (noise floor) ${tv(b, c)}%.4f")

  val gap = (0 until v).map { x =>            // acceptance in context x against 1 - TV(p(x), q(x))
    val us = LazyList.unfold(Rng(6 + x))(r => Some(r.u)).take(400_000).grouped(2)
    val kept = us.count { g => val y = sample(q(x), g(0)); g(1) * q(x)(y) < p(x)(y) }
    (kept / 200_000.0 - (1 - tv(p(x), q(x)))).abs
  }.max
  println(f"acceptance rate vs 1 - TV(p, q), worst context of $v: off by $gap%.4f")

  for l <- List(0.0, 0.1, 0.3, 0.6, 1.0) do
    val q = mix(l)
    val calls = spec(p, q, 4, 0, Rng(5)).take(100_000)
    val kept = 1 - (0 until v).map(x => tv(p(x), q(x))).sum / v
    println(f"draft mix $l%.1f: mean 1 - TV = $kept%.3f, ${calls.map(_.size).sum / 100_000.0}%.2f tokens per target call (k = 4)")

  val (m, t) = (mix(0.3), mix(0.5))
  val d = bigrams(cascade(p, m, t, 4, 0, Rng(7)).flatMap(_._1).iterator, v, n)
  println(f"cascade tiny -> middle -> target, $n tokens: bigram distance to direct ${tv(d, b)}%.4f (noise floor ${tv(b, c)}%.4f)")
  val two = spec(p, m, 4, 0, Rng(8)).take(100_000).map(_.size).sum.toDouble
  val three = cascade(p, m, t, 4, 0, Rng(8)).take(100_000)
  val (tok, mid) = (three.map(_._1.size).sum.toDouble, three.map(_._2).sum.toDouble)
  println(f"per target token: middle drafts alone ${100_000 / two}%.3f target calls + ${400_000 / two}%.3f middle calls; with the tiny model under it ${100_000 / tok}%.3f + ${mid / tok}%.3f")
