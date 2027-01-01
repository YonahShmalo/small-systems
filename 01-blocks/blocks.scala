trait Monoid[A]:
  def e: A
  extension (x: A) def |+|(y: A): A

given Monoid[Long]:
  def e = 0L
  extension (x: Long) def |+|(y: Long) = x + y

given [A, B] => (a: Monoid[A], b: Monoid[B]) => Monoid[(A, B)]:
  def e = (a.e, b.e)
  extension (x: (A, B)) def |+|(y: (A, B)) = (x._1 |+| y._1, x._2 |+| y._2)

// Level k cuts xs into blocks of 2h, h = 2^k. Each cell holds the fold from itself to its
// block's midpoint, so any range that crosses a midpoint is one |+| of two stored cells.
def build[A](xs: Vector[A])(using m: Monoid[A]): Vector[Vector[A]] =
  val n = 2 max Integer.highestOneBit(2 * xs.size - 1)
  Iterator.iterate(1)(_ * 2).takeWhile(_ < n).map { h =>
    xs.padTo(n, m.e).grouped(2 * h).flatMap { b =>
      val (l, r) = b.splitAt(h)
      l.scanRight(m.e)(_ |+| _).init ++ r.scanLeft(m.e)(_ |+| _).tail
    }.toVector
  }.toVector

// fold of xs(i) ... xs(j), i <= j; the top bit where i and j differ names the level
def query[A: Monoid](t: Vector[Vector[A]], i: Int, j: Int): A =
  if i == j then t(0)(i)
  else
    val k = 31 - Integer.numberOfLeadingZeros(i ^ j)
    t(k)(i) |+| t(k)(j)

case class Max(x: Long)
given Monoid[Max]:
  def e = Max(Long.MinValue)
  extension (x: Max) def |+|(y: Max) = if x.x >= y.x then x else y

given [A] => (a: Monoid[A]) => Monoid[Vector[A]]:
  def e = Vector.empty
  extension (x: Vector[A]) def |+|(y: Vector[A]) = x.zipAll(y, a.e, a.e).map(_ |+| _)

// a latency in ms as a one-hot histogram with power-of-two buckets; histograms add bucket-wise
def hist(ms: Long): Vector[Long] = Vector.tabulate(16)(b => if b == 63 - java.lang.Long.numberOfLeadingZeros(ms max 1) then 1L else 0L)
def quantile(h: Vector[Long], q: Double): Long = 1L << h.scanLeft(0L)(_ + _).tail.indexWhere(_ >= q * h.sum)

def check[A: Monoid](xs: Vector[A], r: util.Random) =
  val t = build(xs)
  for _ <- 1 to 500 do
    val i = r.nextInt(xs.size); val j = i + r.nextInt(xs.size - i)
    assert(query(t, i, j) == xs.slice(i, j + 1).reduce(_ |+| _), (xs.size, i, j))

def ns(reps: Int)(f: Int => Long): Long =
  def run = (1 to reps).foldLeft(0L)((s, k) => s + f(k))
  run                                          // warm up the JIT
  val t0 = System.nanoTime
  run
  (System.nanoTime - t0) / reps

@main def blocks =
  val r = util.Random(7)
  for n <- List(1, 2, 3, 5, 8, 13, 100, 1000) do
    val xs = Vector.fill(n)(r.nextLong(1000))
    check(xs, r)                               // sum
    check(xs.map(x => (1L, (x, x * x))), r)    // count, sum, sum of squares: mean and variance
    check(xs.map(Max(_)), r)                   // peak
    check(xs.map(hist), r)                     // latency histogram: any quantile
  println("16000 random ranges over 4 monoids match brute force")

  val n = 1 << 18
  val xs = Vector.fill(n)(r.nextLong(1000))
  val (t, h) = (build(xs), build(xs.map(hist)))
  val qs = Vector.fill(1024)(r.nextInt(n / 2)).map(i => (i, i + n / 4 + r.nextInt(n / 4)))
  val fast = ns(2_000_000)(k => query(t, qs(k & 1023)._1, qs(k & 1023)._2))
  val slow = ns(200)(k => xs.view.slice(qs(k & 1023)._1, qs(k & 1023)._2 + 1).sum)
  println(s"n = $n, ranges of ${n / 4} to ${n / 2} points: query $fast ns, rescan $slow ns, ${slow / fast}x")
  println(s"p99 latency over a range of ${qs(0)._2 - qs(0)._1 + 1} points, one combine: ${quantile(query(h, qs(0)._1, qs(0)._2), 0.99)} ms bucket")
